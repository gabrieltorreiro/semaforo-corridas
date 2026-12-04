package com.semaforocorridas.app.parser

import com.semaforocorridas.app.domain.ParsedOffer
import com.semaforocorridas.app.domain.Platform

/**
 * Parser dedicado para o app Uber Driver (Brasil).
 * Baseado em telas reais:
 * - Valor principal: "R$ 22,05"
 * - Ignora estimativas por km ("Est. de R$1,38/km") e bônus/dinâmico ("+R$ 3,25 incluído")
 * - Nota: "4,82 (214)" ou "★ 4,82"
 * - Trechos: "9 min (3.9 km)" (embarque) e "19 minutos (12.1 km)" (corrida)
 */
class UberParser : PlatformOfferParser {

    override val platform: Platform = Platform.UBER

    private val fareRegex = Regex("R\\$\\s*(\\d{1,3}(?:\\.\\d{3})*(?:,\\d{1,2})|\\d+(?:[.,]\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val uberRatingRegex = Regex("(?:[★⭐]\\s*)?([1-5][.,]\\d{1,2})(?:\\s*\\(\\d+\\))?")
    private val dynamicRegex = Regex("\\+\\s*R\\$\\s*\\d+(?:[.,]\\d{1,2})?.*|din[aâ]mic[ao].*", RegexOption.IGNORE_CASE)

    private val excludedFareHints = listOf(
        "/km", "por km", "est.", "estim", "incluído", "incluido",
        "dinâmic", "dinamic", "adicional", "bônus", "bonus", "taxa", "tarifa base", "passe de ganhos", "ganhos de", "próxima viagem", "proxima viagem", "expira em", "saldo"
    )

    override fun parse(normalizedNodes: List<String>): ParsedOffer? {
        val fare = extractMainFare(normalizedNodes)
        val legs = TextNormalizer.extractLegs(normalizedNodes)
        val rating = extractRating(normalizedNodes)
        val dynamic = normalizedNodes.firstOrNull { dynamicRegex.containsMatchIn(it) }

        if (fare == null && legs.isEmpty()) return null

        val pickup = legs.getOrNull(0)
        val trip = legs.getOrNull(1)

        // Se só apareceu 1 trecho na tela, assume-o como trecho principal sem inventar embarque
        val pickupKm = if (legs.size >= 2) pickup?.distanceKm else 0.0
        val tripKm = if (legs.size >= 2) trip?.distanceKm else pickup?.distanceKm
        val pickupMin = if (legs.size >= 2) pickup?.minutes else 0.0
        val tripMin = if (legs.size >= 2) trip?.minutes else pickup?.minutes

        return ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = fare,
            pickupDistanceKm = pickupKm,
            tripDistanceKm = tripKm,
            pickupMinutes = pickupMin,
            tripMinutes = tripMin,
            passengerRating = rating,
            dynamicInfo = dynamic,
            rawNodesCount = normalizedNodes.size
        )
    }

    private fun extractMainFare(nodes: List<String>): Double? {
        for (node in nodes) {
            val lower = node.lowercase()
            if (node.trimStart().startsWith("+")) continue
            if (excludedFareHints.any { lower.contains(it) }) continue

            val match = fareRegex.find(node) ?: continue
            val value = TextNormalizer.parseDecimal(match.groupValues[1], isCurrency = true)
            if (value != null && value > 0.0) {
                return value
            }
        }
        return null
    }

    private fun extractRating(nodes: List<String>): Double? {
        for (node in nodes) {
            val lower = node.lowercase()
            if (lower.contains("r$") || lower.contains("km") || lower.contains("min") ||
                lower.contains("%") || Regex("\\d+[.,]\\d+\\s*x", RegexOption.IGNORE_CASE).containsMatchIn(lower)
            ) {
                continue
            }
            // Prioriza formato explícito "4,82 (214)" ou "★ 4,82" ou nó curto isolado
            val looksLikeRatingNode = node.contains("(") || node.contains("★") ||
                node.contains("⭐") || node.trim().length <= 5
            if (!looksLikeRatingNode) continue

            val match = uberRatingRegex.find(node) ?: continue
            val value = TextNormalizer.parseDecimal(match.groupValues[1])
            if (value != null && value in 1.0..5.0) {
                return value
            }
        }
        return null
    }
}
