package com.semaforocorridas.app.parser

import com.semaforocorridas.app.domain.ParsedOffer
import com.semaforocorridas.app.domain.Platform

interface PlatformOfferParser {
    val platform: Platform
    fun parse(normalizedNodes: List<String>): ParsedOffer?
}

object OfferParserDispatcher {

    private val uberParser = UberParser()
    private val ninetyNineParser = NinetyNineParser()
    private val genericFallbackParser = GenericFallbackParser()

    fun detectPlatform(packageName: String?): Platform {
        if (packageName.isNullOrBlank()) return Platform.UNKNOWN
        val pkg = packageName.lowercase()
        return when {
            pkg.contains("uber") -> Platform.UBER
            pkg.contains("99") || pkg.contains("didi") -> Platform.NINETY_NINE
            else -> Platform.UNKNOWN
        }
    }

    fun parse(packageName: String?, rawNodes: List<String>): ParsedOffer? {
        if (!TextNormalizer.containsMonetarySignal(rawNodes)) return null
        val normalized = TextNormalizer.mergeFragmentedNodes(rawNodes)
        if (normalized.isEmpty()) return null
        if (!TextNormalizer.isLikelyOfferScreen(normalized)) return null

        val platform = detectPlatform(packageName)
        val primaryResult = when (platform) {
            Platform.UBER -> uberParser.parse(normalized)
            Platform.NINETY_NINE -> ninetyNineParser.parse(normalized)
            Platform.UNKNOWN -> null
        }

        if (primaryResult != null && primaryResult.hasValidFare) {
            return primaryResult
        }

        return genericFallbackParser.parse(normalized)?.copy(
            platform = if (platform != Platform.UNKNOWN) platform else Platform.UNKNOWN
        )
    }
}
