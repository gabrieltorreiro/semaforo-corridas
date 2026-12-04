package com.semaforocorridas.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.semaforocorridas.app.data.DiagnosticStore
import com.semaforocorridas.app.data.UserPreferencesRepository
import com.semaforocorridas.app.domain.PricingConfig
import com.semaforocorridas.app.domain.RideCalculator
import com.semaforocorridas.app.overlay.OverlayManager
import com.semaforocorridas.app.parser.OfferParserDispatcher
import com.semaforocorridas.app.parser.TextNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Serviço de Acessibilidade 100% orientado a eventos e somente leitura.
 * - Sem Foreground Service, sem polling, sem GPS, sem rede, sem cliques automáticos.
 * - Debounce (280ms no XML + 250ms interno) e saída rápida (early-exit) sem padrão "R$".
 * - Gerenciamento seguro de AccessibilityNodeInfo sem retenção de referências.
 */
class OfferAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefsRepo: UserPreferencesRepository
    private lateinit var overlayManager: OverlayManager

    @Volatile
    private var currentConfig: PricingConfig = PricingConfig()

    private var lastProcessedElapsedMs: Long = 0L
    private var lastOfferFingerprint: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefsRepo = UserPreferencesRepository(applicationContext)
        overlayManager = OverlayManager(applicationContext)

        serviceScope.launch {
            prefsRepo.configFlow.collectLatest { config ->
                currentConfig = config
                applyMonitoredPackages(config.monitoredPackages)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val pkg = event.packageName?.toString() ?: return
        val config = currentConfig

        // Filtro rigoroso de pacotes configurados
        if (pkg !in config.monitoredPackages) {
            return
        }

        // Debounce interno de 250ms para manter a CPU ociosa durante animações do mapa
        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessedElapsedMs < DEBOUNCE_MS) {
            return
        }
        lastProcessedElapsedMs = now

        val root = rootInActiveWindow ?: return
        val rawTexts = mutableListOf<String>()
        try {
            collectTextsSafely(root, rawTexts, depth = 0)
        } finally {
            safeRecycle(root)
        }

        // Saída rápida (early-exit): se a tela não contém padrão monetário "R$",
        // encerra imediatamente e fecha eventual overlay de uma oferta anterior.
        if (!TextNormalizer.containsMonetarySignal(rawTexts)) {
            if (overlayManager.isShowing()) {
                overlayManager.hide()
                lastOfferFingerprint = null
            }
            return
        }

        val parsed = OfferParserDispatcher.parse(pkg, rawTexts)
        val merged = if (config.diagnosticModeEnabled) {
            TextNormalizer.mergeFragmentedNodes(rawTexts)
        } else {
            emptyList()
        }

        if (parsed == null) {
            if (config.diagnosticModeEnabled) {
                DiagnosticStore.record(
                    packageName = pkg,
                    rawLines = rawTexts,
                    mergedLines = merged,
                    parseSummary = "Nenhuma oferta identificada"
                )
            }
            if (overlayManager.isShowing()) {
                overlayManager.hide()
                lastOfferFingerprint = null
            }
            return
        }

        val evaluation = RideCalculator.evaluate(parsed, config)

        if (config.diagnosticModeEnabled) {
            val summary = if (evaluation.isPartialRead) {
                "Leitura parcial (fare=${parsed.offerAmountBrl}, km=${parsed.totalDistanceKm}, min=${parsed.totalTripMinutesWithoutBuffer})"
            } else {
                "${evaluation.platform.displayName} | ${evaluation.light} | R$%.2f/h | R$%.2f/km | Lucro R$%.2f"
                    .format(evaluation.netPerHourBrl, evaluation.netPerKmBrl, evaluation.netProfitBrl)
            }
            DiagnosticStore.record(
                packageName = pkg,
                rawLines = rawTexts,
                mergedLines = merged,
                parseSummary = summary
            )
        }

        // Evita redesenhar o overlay repetidamente para a mesma oferta enquanto o timer corre
        val fingerprint = "${parsed.platform}|${parsed.offerAmountBrl}|${parsed.pickupDistanceKm}|${parsed.tripDistanceKm}|${parsed.pickupMinutes}|${parsed.tripMinutes}|${parsed.passengerRating}"
        if (fingerprint == lastOfferFingerprint && overlayManager.isShowing()) {
            return
        }
        lastOfferFingerprint = fingerprint

        overlayManager.show(evaluation, timeoutSeconds = config.overlayTimeoutSeconds)
    }

    override fun onInterrupt() {
        if (::overlayManager.isInitialized) {
            overlayManager.hide()
        }
    }

    override fun onDestroy() {
        if (::overlayManager.isInitialized) {
            overlayManager.hide()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun applyMonitoredPackages(packages: Set<String>) {
        val info: AccessibilityServiceInfo = serviceInfo ?: return
        info.packageNames = if (packages.isEmpty()) {
            PricingConfig.DEFAULT_MONITORED_PACKAGES.toTypedArray()
        } else {
            packages.toTypedArray()
        }
        info.notificationTimeout = 280L
        serviceInfo = info
    }

    /**
     * Percorre a árvore de acessibilidade em pré-ordem (ordem de leitura) reciclando
     * cada nó filho imediatamente após o uso para evitar vazamentos em Android 8–12.
     */
    private fun collectTextsSafely(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        depth: Int
    ) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_NODES) return

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()

        if (!text.isNullOrEmpty()) {
            out.add(text)
        } else if (!desc.isNullOrEmpty()) {
            out.add(desc)
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                collectTextsSafely(child, out, depth + 1)
            } finally {
                safeRecycle(child)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle()
            } catch (_: IllegalStateException) {
                // Nó já reciclado
            }
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 250L
        private const val MAX_TREE_DEPTH = 24
        private const val MAX_NODES = 160
    }
}
