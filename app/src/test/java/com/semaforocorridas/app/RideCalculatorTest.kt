package com.semaforocorridas.app

import com.semaforocorridas.app.domain.ParsedOffer
import com.semaforocorridas.app.domain.Platform
import com.semaforocorridas.app.domain.PricingConfig
import com.semaforocorridas.app.domain.RideCalculator
import com.semaforocorridas.app.domain.TrafficLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideCalculatorTest {

    private val defaultConfig = PricingConfig(
        costPerKmBrl = 0.45,
        extraBufferMinutes = 2.0,
        greenHourlyTargetBrl = 35.0,
        yellowHourlyTargetBrl = 25.0,
        minNetPerKmBrl = 1.20,
        maxPickupDistanceKm = 3.5,
        minPassengerRating = 4.70
    )

    @Test
    fun `11 - Calculo exato do print real 99 Moto R$ 58,10 resulta em VERDE`() {
        // km_total = 2.3 + 18.8 = 21.1 km
        // min_total = 5 + 19 + 2 = 26 min
        // lucro = 58.10 - (21.1 * 0.45) = 58.10 - 9.495 = 48.605
        // R$/h = 48.605 / (26 / 60) = 112.165...
        // R$/km = 48.605 / 21.1 = 2.3035...
        val offer = ParsedOffer(
            platform = Platform.NINETY_NINE,
            offerAmountBrl = 58.10,
            pickupDistanceKm = 2.3,
            tripDistanceKm = 18.8,
            pickupMinutes = 5.0,
            tripMinutes = 19.0,
            passengerRating = 4.96
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertFalse(res.isPartialRead)
        assertEquals(TrafficLight.GREEN, res.light)
        assertNull(res.reason)
        assertEquals(21.1, res.totalDistanceKm, 0.001)
        assertEquals(26.0, res.totalMinutes, 0.001)
        assertEquals(48.605, res.netProfitBrl, 0.001)
        assertEquals(112.165, res.netPerHourBrl, 0.01)
        assertEquals(2.303, res.netPerKmBrl, 0.01)
    }

    @Test
    fun `12 - Calculo exato do print real Uber Moto R$ 22,05 aciona trava Embarque longe`() {
        // km_total = 3.9 + 12.1 = 16.0 km | min_total = 9 + 19 + 2 = 30 min
        // lucro = 22.05 - (16.0 * 0.45) = 22.05 - 7.20 = 14.85
        // R$/h = 14.85 / 0.5 = 29.70/h | R$/km = 14.85 / 16.0 = 0.928/km
        // Embarque 3.9 km > max 3.5 km -> VERMELHO ("Embarque longe")
        val offer = ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = 22.05,
            pickupDistanceKm = 3.9,
            tripDistanceKm = 12.1,
            pickupMinutes = 9.0,
            tripMinutes = 19.0,
            passengerRating = 4.82
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertEquals(TrafficLight.RED, res.light)
        assertEquals("Embarque longe", res.reason)
        assertEquals(14.85, res.netProfitBrl, 0.001)
        assertEquals(29.70, res.netPerHourBrl, 0.01)
        assertEquals(0.928, res.netPerKmBrl, 0.01)
    }

    @Test
    fun `13 - Oferta intermediaria sem violar travas resulta em AMARELO`() {
        // km_total = 1.0 + 7.0 = 8.0 km | min_total = 3 + 15 + 2 = 20 min
        // lucro = 14.00 - (8.0 * 0.45) = 10.40
        // R$/h = 10.40 / (20/60) = 31.20/h (entre 25 e 35)
        // R$/km = 10.40 / 8.0 = 1.30/km (>= 1.20)
        val offer = ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = 14.00,
            pickupDistanceKm = 1.0,
            tripDistanceKm = 7.0,
            pickupMinutes = 3.0,
            tripMinutes = 15.0,
            passengerRating = 4.90
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertEquals(TrafficLight.YELLOW, res.light)
        assertEquals(31.20, res.netPerHourBrl, 0.01)
        assertEquals(1.30, res.netPerKmBrl, 0.01)
    }

    @Test
    fun `14 - Nota do passageiro abaixo do minimo aciona trava Nota baixa`() {
        val offer = ParsedOffer(
            platform = Platform.NINETY_NINE,
            offerAmountBrl = 25.00,
            pickupDistanceKm = 0.8,
            tripDistanceKm = 5.2,
            pickupMinutes = 3.0,
            tripMinutes = 12.0,
            passengerRating = 4.45
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertEquals(TrafficLight.RED, res.light)
        assertEquals("Nota baixa", res.reason)
    }

    @Test
    fun `15 - Valor liquido por km abaixo do piso aciona trava R$ por km baixo`() {
        // km_total = 1.0 + 19.0 = 20 km | min_total = 2 + 22 + 2 = 26 min
        // lucro = 30.0 - 9.0 = 21.0 | R$/h = 48.46 (alto) | R$/km = 1.05 (< 1.20)
        val offer = ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = 30.00,
            pickupDistanceKm = 1.0,
            tripDistanceKm = 19.0,
            pickupMinutes = 2.0,
            tripMinutes = 22.0,
            passengerRating = 4.95
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertEquals(TrafficLight.RED, res.light)
        assertEquals("R$/km baixo", res.reason)
    }

    @Test
    fun `16 - Distancia igual a zero retorna Leitura parcial sem divisao por zero`() {
        val offer = ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = 15.00,
            pickupDistanceKm = 0.0,
            tripDistanceKm = 0.0,
            pickupMinutes = 5.0,
            tripMinutes = 10.0
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertTrue(res.isPartialRead)
        assertEquals(TrafficLight.NEUTRAL, res.light)
        assertEquals("Leitura parcial", res.reason)
    }

    @Test
    fun `17 - Tempo igual a zero retorna Leitura parcial sem divisao por zero`() {
        val offer = ParsedOffer(
            platform = Platform.NINETY_NINE,
            offerAmountBrl = 18.00,
            pickupDistanceKm = 1.0,
            tripDistanceKm = 4.0,
            pickupMinutes = 0.0,
            tripMinutes = 0.0
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertTrue(res.isPartialRead)
        assertEquals(TrafficLight.NEUTRAL, res.light)
        assertEquals("Leitura parcial", res.reason)
    }

    @Test
    fun `18 - Valor da oferta ausente retorna Leitura parcial com seguranca`() {
        val offer = ParsedOffer(
            platform = Platform.UBER,
            offerAmountBrl = null,
            pickupDistanceKm = 1.0,
            tripDistanceKm = 5.0,
            pickupMinutes = 4.0,
            tripMinutes = 12.0
        )
        val res = RideCalculator.evaluate(offer, defaultConfig)
        assertTrue(res.isPartialRead)
        assertEquals(TrafficLight.NEUTRAL, res.light)
        assertEquals("Leitura parcial", res.reason)
    }
}
