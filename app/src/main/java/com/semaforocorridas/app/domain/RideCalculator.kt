package com.semaforocorridas.app.domain

object RideCalculator {

    fun evaluate(offer: ParsedOffer, config: PricingConfig): EvaluationResult {
        val fare = offer.offerAmountBrl
        val pickupKm = offer.pickupDistanceKm
        val tripKm = offer.tripDistanceKm
        val pickupMin = offer.pickupMinutes
        val tripMin = offer.tripMinutes

        // Exige valor bruto positivo e distância/tempo essenciais positivos (sem divisão por zero)
        val totalKm = (pickupKm ?: 0.0) + (tripKm ?: 0.0)
        val rawMinutes = (pickupMin ?: 0.0) + (tripMin ?: 0.0)

        if (fare == null || fare <= 0.0 || totalKm <= 0.0 || rawMinutes <= 0.0) {
            return EvaluationResult(
                platform = offer.platform,
                light = TrafficLight.NEUTRAL,
                isPartialRead = true,
                grossFareBrl = fare ?: 0.0,
                totalDistanceKm = totalKm,
                totalMinutes = if (rawMinutes > 0.0) rawMinutes + config.extraBufferMinutes.coerceAtLeast(0.0) else 0.0,
                netProfitBrl = 0.0,
                netPerHourBrl = 0.0,
                netPerKmBrl = 0.0,
                pickupDistanceKm = pickupKm,
                passengerRating = offer.passengerRating,
                reason = "Leitura parcial"
            )
        }

        val safeBuffer = config.extraBufferMinutes.coerceAtLeast(0.0)
        val safeCostPerKm = config.costPerKmBrl.coerceAtLeast(0.0)

        // Fórmulas obrigatórias:
        // km_total = km_embarque + km_corrida
        // min_total = min_embarque + min_corrida + min_buffer
        // lucro_liquido = valor_oferta - (km_total * custo_por_km)
        // valor_liquido_hora = lucro_liquido / (min_total / 60.0)
        // valor_liquido_km = lucro_liquido / km_total
        val totalMinutes = rawMinutes + safeBuffer
        val netProfit = fare - (totalKm * safeCostPerKm)
        val netPerHour = netProfit / (totalMinutes / 60.0)
        val netPerKm = netProfit / totalKm

        // Travas eliminatórias (Vermelho imediato com motivo curto)
        val reasons = mutableListOf<String>()

        if (pickupKm != null && config.maxPickupDistanceKm > 0.0 && pickupKm > config.maxPickupDistanceKm) {
            reasons.add("Embarque longe")
        }
        if (offer.passengerRating != null && config.minPassengerRating > 0.0 && offer.passengerRating < config.minPassengerRating) {
            reasons.add("Nota baixa")
        }
        if (netPerKm < config.minNetPerKmBrl) {
            reasons.add("R$/km baixo")
        }
        if (netPerHour < config.yellowHourlyTargetBrl) {
            reasons.add("R$/h baixo")
        }

        val light = when {
            reasons.isNotEmpty() -> TrafficLight.RED
            netPerHour >= config.greenHourlyTargetBrl -> TrafficLight.GREEN
            else -> TrafficLight.YELLOW
        }

        val shortReason = when {
            reasons.isNotEmpty() -> reasons.first()
            light == TrafficLight.YELLOW -> "Faixa amarela"
            else -> null
        }

        return EvaluationResult(
            platform = offer.platform,
            light = light,
            isPartialRead = false,
            grossFareBrl = fare,
            totalDistanceKm = totalKm,
            totalMinutes = totalMinutes,
            netProfitBrl = netProfit,
            netPerHourBrl = netPerHour,
            netPerKmBrl = netPerKm,
            pickupDistanceKm = pickupKm,
            passengerRating = offer.passengerRating,
            reason = shortReason
        )
    }
}
