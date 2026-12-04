package com.semaforocorridas.app.domain

enum class Platform(val displayName: String) {
    UBER("Uber"),
    NINETY_NINE("99"),
    UNKNOWN("Oferta")
}

data class LegEstimate(
    val minutes: Double,
    val distanceKm: Double
)

data class ParsedOffer(
    val platform: Platform,
    val offerAmountBrl: Double?,
    val pickupDistanceKm: Double?,
    val tripDistanceKm: Double?,
    val pickupMinutes: Double?,
    val tripMinutes: Double?,
    val passengerRating: Double? = null,
    val dynamicInfo: String? = null,
    val rawNodesCount: Int = 0
) {
    val hasValidFare: Boolean
        get() = (offerAmountBrl ?: 0.0) > 0.0

    val totalDistanceKm: Double
        get() = (pickupDistanceKm ?: 0.0) + (tripDistanceKm ?: 0.0)

    val totalTripMinutesWithoutBuffer: Double
        get() = (pickupMinutes ?: 0.0) + (tripMinutes ?: 0.0)
}

data class PricingConfig(
    val costPerKmBrl: Double = 0.45,
    val extraBufferMinutes: Double = 2.0,
    val greenHourlyTargetBrl: Double = 35.0,
    val yellowHourlyTargetBrl: Double = 25.0,
    val minNetPerKmBrl: Double = 1.20,
    val maxPickupDistanceKm: Double = 3.5,
    val minPassengerRating: Double = 4.70,
    val overlayTimeoutSeconds: Int = 15,
    val diagnosticModeEnabled: Boolean = false,
    val discoverAnyPackageTemp: Boolean = false,
    val monitoredPackages: Set<String> = DEFAULT_MONITORED_PACKAGES
) {
    companion object {
        val DEFAULT_MONITORED_PACKAGES = setOf(
            "com.ubercab.driver",
            "com.app99.driver",
            "com.taxis99.driver",
            "com.didi.brazil.driver",
            "com.didiglobal.driver"
        )
    }
}

enum class TrafficLight {
    GREEN,
    YELLOW,
    RED,
    NEUTRAL
}

data class EvaluationResult(
    val platform: Platform,
    val light: TrafficLight,
    val isPartialRead: Boolean,
    val grossFareBrl: Double,
    val totalDistanceKm: Double,
    val totalMinutes: Double,
    val netProfitBrl: Double,
    val netPerHourBrl: Double,
    val netPerKmBrl: Double,
    val pickupDistanceKm: Double?,
    val passengerRating: Double?,
    val reason: String? = null
)
