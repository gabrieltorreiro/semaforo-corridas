package com.semaforocorridas.app.parser

import com.semaforocorridas.app.domain.LegEstimate

object TextNormalizer {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CURRENCY_ONLY_REGEX = Regex("^[+-]?\\s*R\\$$", RegexOption.IGNORE_CASE)
    private val NUMBER_START_REGEX = Regex("^\\d+(?:[.,]\\d+)?.*")
    private val PURE_DECIMAL_SEP_REGEX = Regex("^[.,]$")
    private val CENTS_ONLY_REGEX = Regex("^\\d{1,2}$")
    private val UNIT_ONLY_REGEX = Regex(
        "^(?:/km|km|m|metros?|min|mins|minutos?|h|hr|hrs|horas?|inclu[ií]do|incl\\.?)$",
        RegexOption.IGNORE_CASE
    )
    private val HOUR_ONLY_REGEX = Regex("^\\d+\\s*(?:h|hr|hrs|horas?)$", RegexOption.IGNORE_CASE)
    private val MIN_START_REGEX = Regex("^\\d+\\s*(?:min|mins|minutos?)\\b.*", RegexOption.IGNORE_CASE)
    private val TIME_ONLY_LINE_REGEX = Regex(
        "^(?:\\d+\\s*(?:h|hr|hrs|horas?)\\s*(?:e\\s*)?)?(?:\\d+\\s*(?:min|mins|minutos?)|\\d+\\s*(?:h|hr|hrs|horas?))$",
        RegexOption.IGNORE_CASE
    )
    private val PAREN_DIST_REGEX = Regex(
        "^\\(?\\s*\\d+(?:[.,]\\d+)?\\s*(?:km|m|metros?)\\s*\\)?$",
        RegexOption.IGNORE_CASE
    )
    private val STAR_ONLY_REGEX = Regex("^[★⭐]$")

    private val DISTANCE_KM_REGEX = Regex(
        "(\\d+(?:[.,]\\d+)?)\\s*(?:km|quil[oô]metros?)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DISTANCE_M_REGEX = Regex(
        "(\\d+(?:[.,]\\d+)?)\\s*(?:metros?|m)\\b(?!in)",
        RegexOption.IGNORE_CASE
    )
    private val DURATION_HOUR_MIN_REGEX = Regex(
        "(\\d+)\\s*(?:h|hr|hrs|horas?)\\b(?:\\s*(?:e\\s*)?(\\d+)\\s*(?:min|mins|minutos?|m)\\b)?",
        RegexOption.IGNORE_CASE
    )
    private val DURATION_MIN_ONLY_REGEX = Regex(
        "(\\d+(?:[.,]\\d+)?)\\s*(?:minutos?|mins?|min)\\b",
        RegexOption.IGNORE_CASE
    )

    private val MONETARY_PATTERN = Regex("R\\$", RegexOption.IGNORE_CASE)

    fun containsMonetarySignal(rawNodes: List<String>): Boolean {
        return rawNodes.any { MONETARY_PATTERN.containsMatchIn(it) }
    }

    private val OFFER_CTA_KEYWORDS = listOf(
        "aceitar", "tocar para aceitar", "confirmar corrida", "confirmar viagem", "exclusivo"
    )

    /**
     * Evita falsos positivos no mapa ocioso (ex.: "O Passe de ganhos de R$ 300 está ativo").
     * Exige presença de R$ combinada a botão de oferta ("Aceitar") ou ao menos 1 trecho (tempo + distância).
     */
    fun isLikelyOfferScreen(normalizedNodes: List<String>): Boolean {
        if (!containsMonetarySignal(normalizedNodes)) return false
        val hasOfferCta = normalizedNodes.any { node ->
            val l = node.lowercase()
            OFFER_CTA_KEYWORDS.any { l == it || l.contains(it) }
        }
        if (hasOfferCta) return true
        return extractLegs(normalizedNodes).isNotEmpty()
    }

    /**
     * Limpa espaços, remove duplicatas consecutivas e funde nós vizinhos fragmentados
     * (ex.: ["R$", "14,50"] -> ["R$ 14,50"], ["R$", "14", ",", "50"] -> ["R$ 14,50"],
     * ["1 h", "10 min"] -> ["1 h 10 min"], ["9 min", "(3.9 km)"] -> ["9 min (3.9 km)"]).
     */
    fun mergeFragmentedNodes(rawNodes: List<String>): List<String> {
        val cleaned = rawNodes
            .flatMap { it.split('\n', '\r') }
            .map { it.replace('\u00A0', ' ').replace(WHITESPACE_REGEX, " ").trim() }
            .filter { it.isNotEmpty() }

        if (cleaned.isEmpty()) return emptyList()

        // Passo 1: unir pontuação e unidades soltas (ex.: "R$", "14", ",", "50", "/km", "600", "m")
        val pass1 = mutableListOf<String>()
        var i = 0
        while (i < cleaned.size) {
            var current = cleaned[i]
            var j = i + 1

            while (j < cleaned.size) {
                val next = cleaned[j]
                val merged = when {
                    // "R$" + "14,50" ou "+R$" + "3,25"
                    CURRENCY_ONLY_REGEX.matches(current) && NUMBER_START_REGEX.matches(next) ->
                        "$current $next"
                    // "R$ 14" + "," ou "14" + ","
                    current.last().isDigit() && PURE_DECIMAL_SEP_REGEX.matches(next) ->
                        "$current$next"
                    // "R$ 14," + "50"
                    (current.endsWith(",") || current.endsWith(".")) && CENTS_ONLY_REGEX.matches(next) ->
                        "$current$next"
                    // "R$ 1,38" + "/km"
                    next.equals("/km", ignoreCase = true) && MONETARY_PATTERN.containsMatchIn(current) ->
                        "$current$next"
                    // "600" + "m", "9" + "min", "+R$ 3,25" + "incluído"
                    UNIT_ONLY_REGEX.matches(next) && current.any { it.isDigit() } ->
                        "$current $next"
                    // "(" + "600 m" ou "(600 m" + ")"
                    current == "(" -> "$current$next"
                    next == ")" && current.contains("(") && !current.contains(")") -> "$current$next"
                    // "★" + "4,82"
                    STAR_ONLY_REGEX.matches(current) && NUMBER_START_REGEX.matches(next) ->
                        "$current $next"
                    else -> null
                }

                if (merged != null) {
                    current = merged
                    j++
                } else {
                    break
                }
            }

            if (pass1.lastOrNull() != current) {
                pass1.add(current)
            }
            i = j
        }

        // Passo 2: unir "1 h" + "10 min" e "9 min" + "(3.9 km)"
        val pass2 = mutableListOf<String>()
        var k = 0
        while (k < pass1.size) {
            var current = pass1[k]
            var nextIdx = k + 1

            while (nextIdx < pass1.size) {
                val next = pass1[nextIdx]
                val merged = when {
                    HOUR_ONLY_REGEX.matches(current) && MIN_START_REGEX.matches(next) ->
                        "$current $next"
                    TIME_ONLY_LINE_REGEX.matches(current) && PAREN_DIST_REGEX.matches(next) ->
                        "$current $next"
                    else -> null
                }
                if (merged != null) {
                    current = merged
                    nextIdx++
                } else {
                    break
                }
            }

            if (pass2.lastOrNull() != current) {
                pass2.add(current)
            }
            k = nextIdx
        }

        return pass2
    }

    /**
     * Converte números no padrão brasileiro ("22,05", "1.250,40") ou com ponto decimal ("3.9", "12.1").
     */
    fun parseDecimal(raw: String, isCurrency: Boolean = false): Double? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val normalized = when {
            trimmed.contains('.') && trimmed.contains(',') -> {
                // Ex.: "1.250,40" -> "1250.40"
                trimmed.replace(".", "").replace(",", ".")
            }
            trimmed.contains(',') -> {
                trimmed.replace(",", ".")
            }
            isCurrency && Regex("^\\d{1,3}(?:\\.\\d{3})+$").matches(trimmed) -> {
                // Ex.: "R$ 1.200" -> "1200"
                trimmed.replace(".", "")
            }
            else -> trimmed
        }
        return normalized.toDoubleOrNull()
    }

    fun parseDistanceKm(text: String): Double? {
        // Ignora valores por km como "R$1,38/km"
        if (text.contains("/km", ignoreCase = true) || text.contains("por km", ignoreCase = true)) {
            return null
        }
        val kmMatch = DISTANCE_KM_REGEX.find(text)
        if (kmMatch != null) {
            return parseDecimal(kmMatch.groupValues[1])
        }
        val mMatch = DISTANCE_M_REGEX.find(text)
        if (mMatch != null) {
            val meters = parseDecimal(mMatch.groupValues[1]) ?: return null
            return meters / 1000.0
        }
        return null
    }

    fun parseDurationMinutes(text: String): Double? {
        val hmMatch = DURATION_HOUR_MIN_REGEX.find(text)
        if (hmMatch != null) {
            val hours = hmMatch.groupValues[1].toDoubleOrNull() ?: return null
            val mins = hmMatch.groupValues[2].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
            return hours * 60.0 + mins
        }
        val minMatch = DURATION_MIN_ONLY_REGEX.find(text)
        if (minMatch != null) {
            return parseDecimal(minMatch.groupValues[1])
        }
        return null
    }

    /**
     * Extrai pares (tempo em minutos, distância em km) na ordem de leitura.
     * Suporta formatos combinados ("9 min (3.9 km)", "19 minutos (12.1 km)", "5 min (2,3 km)",
     * "1 h 10 min (42 km)") e também nós adjacentes separados ("5 min" seguido de "2,3 km").
     */
    fun extractLegs(nodes: List<String>): List<LegEstimate> {
        val legs = mutableListOf<LegEstimate>()
        var i = 0
        while (i < nodes.size) {
            val line = nodes[i]
            val mins = parseDurationMinutes(line)
            val dist = parseDistanceKm(line)

            if (mins != null && dist != null) {
                legs.add(LegEstimate(minutes = mins, distanceKm = dist))
                i++
                continue
            }

            // Fallback: tempo em um nó e distância no nó imediatamente vizinho
            if (mins != null && dist == null && i + 1 < nodes.size) {
                val nextDist = parseDistanceKm(nodes[i + 1])
                val nextMins = parseDurationMinutes(nodes[i + 1])
                if (nextDist != null && nextMins == null) {
                    legs.add(LegEstimate(minutes = mins, distanceKm = nextDist))
                    i += 2
                    continue
                }
            }

            if (dist != null && mins == null && i + 1 < nodes.size) {
                val nextMins = parseDurationMinutes(nodes[i + 1])
                val nextDist = parseDistanceKm(nodes[i + 1])
                if (nextMins != null && nextDist == null) {
                    legs.add(LegEstimate(minutes = nextMins, distanceKm = dist))
                    i += 2
                    continue
                }
            }

            i++
        }
        return legs
    }
}
