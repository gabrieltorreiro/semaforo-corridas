package com.semaforocorridas.app.parser

import com.semaforocorridas.app.domain.ParsedOffer
import com.semaforocorridas.app.domain.Platform

/**
 * Parser dedicado para o app 99 Motorista / 99Moto (Brasil).
 * Baseado em telas reais:
 * - Valor principal: "R$58,10" (frequentemente sem espaço após R$)
 * - Dinâmico: "2,5x" ou "R$0,94 Tarifa base dinâmica incl."
 * - Ignora "R$2,76/km", "0% de Taxa99 semanal", "R$0,94 Tarifa base dinâmica incl."
 * - Nota: "4,96 • 657 corridas"
 * - Trechos: "5 min (2,3 km)" (embarque) e "19 min (18,8 km)" (corrida)
 */
class NinetyNineParser : PlatformOfferParser {

    override val platform: Platform = Platform.NINETY_NINE

    private val fareRegex = Regex("R\\$\\s*(\\d{1,3}(?:\\.\\d{3})*(?:,\\d{1,2})|\\d+(?:[.,]\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rating99Regex = Regex("(?:[★⭐]\\s*)?([1-5][.,]\\d{1,2})(?:\\s*[•·-]\\s*\\d+\\s*corridas?)?", RegexOption.IGNORE_CASE)
    private val dynamicRegex = Regex("(\\d+[.,]\\d+\\s*x|tarifa base din[aâ]mica.*)", RegexOption.IGNORE_CASE)

    private val excludedFareHints = listOf(
        "/km", "por km", "tarifa base", "passe de ganhos", "ganhos de", "próxima viagem", "proxima viagem", "expira em", "saldo", "dinâmic", "dinamic", "incl.", "incluído",
        "incluido", "taxa99", "taxa 99", "bônus", "bonus", "adicional"
    )

    override fun parse(normalizedNodes: List<String>): ParsedOffer? {
        val fare = extractMainFare(normalizedNodes)
        val legs = TextNormalizer.extractLegs(normalizedNodes)
        val rating = extractRating(normalizedNodes)
        val dynamic = normalizedNodes.firstOrNull { dynamicRegex.containsMatchIn(it) }

        if (fare == null && legs.isEmpty()) return null

        val pickup = legs.getOrNull(0)
        val trip = legs.getOrNull(1)

        val pickupKm = if (legs.size >= 2) pickup?.distanceKm else 0.0
        val tripKm = if (legs.size >= 2) trip?.distanceKm else pickup?.distanceKm
        val pickupMin = if (legs.size >= 2) pickup?.minutes else 0.0
        val tripMin = if (legs.size >= 2) trip?.minutes else pickup?.minutes

        return ParsedOffer(
            platform = Platform.NINETY_NINE,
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
            val looksLikeRatingNode = lower.contains("corrida") || node.contains("•") ||
                node.contains("·") || node.contains("★") || node.contains("⭐") ||
                node.trim().length <= 5
            if (!looksLikeRatingNode) continue

            val match = rating99Regex.find(node) ?: continue
            val value = TextNormalizer.parseDecimal(match.groupValues[1])
            if (value != null && value in 1.0..5.0) {
                return value
            }
        }
        return null
    }
}
