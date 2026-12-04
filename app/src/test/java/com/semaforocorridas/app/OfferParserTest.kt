package com.semaforocorridas.app

import com.semaforocorridas.app.domain.Platform
import com.semaforocorridas.app.parser.OfferParserDispatcher
import com.semaforocorridas.app.parser.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferParserTest {

    @Test
    fun `01 - Print real Uber Moto R$ 22,05 com ponto decimal e minutos por extenso`() {
        val nodes = listOf(
            "Moto",
            "Exclusivo",
            "R$ 22,05",
            "Est. de R$1,38/km",
            "4,82 (214)",
            "Verificado",
            "+R$ 3,25 incluído",
            "9 min (3.9 km)",
            "Rua Rosa Caride, Porto Novo, São Gonçalo",
            "19 minutos (12.1 km)",
            "R. Pinheiro Chagas, 737, Coelho, São Gonçalo",
            "Aceitar"
        )
        val offer = OfferParserDispatcher.parse("com.ubercab.driver", nodes)
        assertNotNull(offer)
        assertEquals(Platform.UBER, offer!!.platform)
        assertEquals(22.05, offer.offerAmountBrl!!, 0.001)
        assertEquals(3.9, offer.pickupDistanceKm!!, 0.001)
        assertEquals(12.1, offer.tripDistanceKm!!, 0.001)
        assertEquals(9.0, offer.pickupMinutes!!, 0.001)
        assertEquals(19.0, offer.tripMinutes!!, 0.001)
        assertEquals(4.82, offer.passengerRating!!, 0.001)
        assertNotNull(offer.dynamicInfo)
    }

    @Test
    fun `02 - Print real 99 Moto R$ 58,10 com dinamico 2,5x e tarifa base dinamica`() {
        val nodes = listOf(
            "Moto",
            "R$58,10",
            "2,5x",
            "R$2,76/km",
            "0% de Taxa99 semanal",
            "R$0,94 Tarifa base dinâmica incl.",
            "4,96 • 657 corridas",
            "Perfil Essencial",
            "5 min (2,3 km)",
            "Sky, Mutua",
            "19 min (18,8 km)",
            "Rua Rufino Adam Saens, 344, Viçoso Jardim",
            "Aceitar"
        )
        val offer = OfferParserDispatcher.parse("com.taxis99.driver", nodes)
        assertNotNull(offer)
        assertEquals(Platform.NINETY_NINE, offer!!.platform)
        assertEquals(58.10, offer.offerAmountBrl!!, 0.001)
        assertEquals(2.3, offer.pickupDistanceKm!!, 0.001)
        assertEquals(18.8, offer.tripDistanceKm!!, 0.001)
        assertEquals(5.0, offer.pickupMinutes!!, 0.001)
        assertEquals(19.0, offer.tripMinutes!!, 0.001)
        assertEquals(4.96, offer.passengerRating!!, 0.001)
        assertEquals("2,5x", offer.dynamicInfo)
    }

    @Test
    fun `03 - Distancias em metros convertidas corretamente para km`() {
        val nodes = listOf(
            "Moto",
            "R$ 9,50",
            "4,91 (88)",
            "3 min (600 m)",
            "Rua A",
            "7 min (1,8 km)",
            "Rua B"
        )
        val offer = OfferParserDispatcher.parse("com.ubercab.driver", nodes)!!
        assertEquals(0.6, offer.pickupDistanceKm!!, 0.001)
        assertEquals(1.8, offer.tripDistanceKm!!, 0.001)
        assertEquals(2.4, offer.totalDistanceKm, 0.001)
    }

    @Test
    fun `04 - Tempo acima de 1 hora convertido para minutos totais`() {
        val nodes = listOf(
            "R$ 92,00",
            "4,90 • 120 corridas",
            "8 min (2,5 km)",
            "1 h 10 min (44,5 km)"
        )
        val offer = OfferParserDispatcher.parse("com.didi.brazil.driver", nodes)!!
        assertEquals(8.0, offer.pickupMinutes!!, 0.001)
        assertEquals(70.0, offer.tripMinutes!!, 0.001)
        assertEquals(47.0, offer.totalDistanceKm, 0.001)
    }

    @Test
    fun `05 - Nos de texto quebrados R$ e valor em nos vizinhos`() {
        val nodes = listOf(
            "R$",
            "14,50",
            "★",
            "4,85",
            "4",
            "min",
            "(",
            "850",
            "m",
            ")",
            "12",
            "min",
            "(4,2 km)"
        )
        val offer = OfferParserDispatcher.parse("com.ubercab.driver", nodes)!!
        assertEquals(14.50, offer.offerAmountBrl!!, 0.001)
        assertEquals(0.85, offer.pickupDistanceKm!!, 0.001)
        assertEquals(4.2, offer.tripDistanceKm!!, 0.001)
        assertEquals(4.0, offer.pickupMinutes!!, 0.001)
        assertEquals(12.0, offer.tripMinutes!!, 0.001)
        assertEquals(4.85, offer.passengerRating!!, 0.001)
    }

    @Test
    fun `06 - Nos quebrados em 4 pedacos para centavos R$ 14 , 50`() {
        val nodes = listOf("R$", "14", ",", "50", "5 min (1,0 km)", "10 min (3,0 km)")
        val merged = TextNormalizer.mergeFragmentedNodes(nodes)
        assertTrue(merged.any { it == "R$ 14,50" })
        val offer = OfferParserDispatcher.parse("com.taxis99.driver", nodes)!!
        assertEquals(14.50, offer.offerAmountBrl!!, 0.001)
    }

    @Test
    fun `07 - Saida rapida early-exit quando tela nao possui padrao monetario`() {
        val mapScreenNodes = listOf("Você está online", "Procurando corridas", "São Gonçalo", "66%")
        assertFalse(TextNormalizer.containsMonetarySignal(mapScreenNodes))
        assertNull(OfferParserDispatcher.parse("com.ubercab.driver", mapScreenNodes))
    }

    @Test
    fun `08 - Nao confunde multiplicador dinamico 2,5x com nota do passageiro`() {
        val nodes = listOf(
            "R$ 32,00",
            "2,5x",
            "5 min (1,2 km)",
            "15 min (7,8 km)"
        )
        val offer = OfferParserDispatcher.parse("com.taxis99.driver", nodes)!!
        assertNull(offer.passengerRating)
    }

    @Test
    fun `09 - Tempo e distancia em nos adjacentes separados sem parenteses`() {
        val nodes = listOf(
            "R$ 18,40",
            "6 min",
            "1,5 km",
            "Rua Origem",
            "14 min",
            "6,5 km",
            "Rua Destino"
        )
        val offer = OfferParserDispatcher.parse("com.didiglobal.driver", nodes)!!
        assertEquals(6.0, offer.pickupMinutes!!, 0.001)
        assertEquals(1.5, offer.pickupDistanceKm!!, 0.001)
        assertEquals(14.0, offer.tripMinutes!!, 0.001)
        assertEquals(6.5, offer.tripDistanceKm!!, 0.001)
    }

    @Test
    fun `10 - Fallback generico funciona para pacote desconhecido`() {
        val nodes = listOf(
            "Nova solicitação",
            "R$ 26,00",
            "4 min (1,1 km)",
            "16 min (8,9 km)"
        )
        val offer = OfferParserDispatcher.parse("com.custom.driver", nodes)!!
        assertEquals(Platform.UNKNOWN, offer.platform)
        assertEquals(26.0, offer.offerAmountBrl!!, 0.001)
        assertEquals(10.0, offer.totalDistanceKm, 0.001)
        assertEquals(20.0, offer.totalTripMinutesWithoutBuffer, 0.001)
    }

    @Test
    fun `19 - Mapa ocioso da Uber com Passe de ganhos de R$ 300 nao gera falso positivo`() {
        val idleMapNodes = listOf(
            "Página inicial",
            "Uber Pro Azul",
            "Você está offline",
            "O Passe de ganhos de R$ 300 está ativo",
            "Expira em 26 de mai., 01:29",
            "+R$ 5,50",
            "+R$ 3,25",
            "+R$ 2,25",
            "+R$ 11"
        )
        assertNull(OfferParserDispatcher.parse("com.ubercab.driver", idleMapNodes))
    }

    @Test
    fun `20 - Print real 99 Moto R$ 5,90 com badge Area de risco na linha do embarque`() {
        val nodes = listOf(
            "Moto",
            "R$5,90",
            "1,2x",
            "R$1,19/km",
            "0% de Taxa99 semanal",
            "R$0,56 Tarifa base dinâmica incl.",
            "4,97 • 767 corridas",
            "Perfil Essencial",
            "8 min (2,2 km) Área de risco",
            "Rua Sen. Melo Viana, 47, Itaúna",
            "5 min (2,7 km)",
            "AvenidaTrindade, 527 , Trindade",
            "Aceitar"
        )
        val offer = OfferParserDispatcher.parse("com.app99.driver", nodes)!!
        assertEquals(Platform.NINETY_NINE, offer.platform)
        assertEquals(5.90, offer.offerAmountBrl!!, 0.001)
        assertEquals(2.2, offer.pickupDistanceKm!!, 0.001)
        assertEquals(2.7, offer.tripDistanceKm!!, 0.001)
        assertEquals(8.0, offer.pickupMinutes!!, 0.001)
        assertEquals(5.0, offer.tripMinutes!!, 0.001)
        assertEquals(4.97, offer.passengerRating!!, 0.001)
    }
}
