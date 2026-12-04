package com.semaforocorridas.app.parser

import com.semaforocorridas.app.domain.ParsedOffer
import com.semaforocorridas.app.domain.Platform

/**
 * Fallback genérico independente de plataforma caso Uber ou 99 alterem drasticamente o layout.
 */
class GenericFallbackParser : PlatformOfferParser {

    override val platform: Platform = Platform.UNKNOWN

    private val fareRegex = Regex("R\\$\\s*(\\d{1,3}(?:\\.\\d{3})*(?:,\\d{1,2})|\\d+(?:[.,]\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val ratingRegex = Regex("(?:[★⭐]\\s*)?([1-5][.,]\\d{1,2})(?!\\s*[xX%])")

    private val excludedFareHints = listOf(
        "/km", "por km", "est.", "tarifa base", "passe de ganhos", "ganhos de", "próxima viagem", "proxima viagem", "expira em", "saldo", "incluído", "incluido", "incl.", "taxa", "bônus", "bonus"
    )

    override fun parse(normalizedNodes: List<String>): ParsedOffer? {
        val fare = normalizedNodes
            .asSequence()
            .filterNot { it.trimStart().startsWith("+") }
            .filterNot { node -> excludedFareHints.any { node.lowercase().contains(it) } }
            .mapNotNull { fareRegex.find(it)?.groupValues?.get(1) }
            .mapNotNull { TextNormalizer.parseDecimal(it, isCurrency = true) }
            .firstOrNull { it > 0.0 }

        val legs = TextNormalizer.extractLegs(normalizedNodes)
        if (fare == null && legs.isEmpty()) return null

        val rating = normalizedNodes
            .asSequence()
            .filterNot { node ->
                val l = node.lowercase()
                l.contains("r$") || l.contains("km") || l.contains("min") || l.contains("%") ||
                    Regex("\\d+[.,]\\d+\\s*x", RegexOption.IGNORE_CASE).containsMatchIn(l)
            }
            .mapNotNull { ratingRegex.find(it)?.groupValues?.get(1) }
            .mapNotNull { TextNormalizer.parseDecimal(it) }
            .firstOrNull { it in 1.0..5.0 }

        val pickup = legs.getOrNull(0)
        val trip = legs.getOrNull(1)

        return ParsedOffer(
            platform = Platform.UNKNOWN,
            offerAmountBrl = fare,
            pickupDistanceKm = if (legs.size >= 2) pickup?.distanceKm else 0.0,
            tripDistanceKm = if (legs.size >= 2) trip?.distanceKm else pickup?.distanceKm,
            pickupMinutes = if (legs.size >= 2) pickup?.minutes else 0.0,
            tripMinutes = if (legs.size >= 2) trip?.minutes else pickup?.minutes,
            passengerRating = rating,
            rawNodesCount = normalizedNodes.size
        )
    }
}
