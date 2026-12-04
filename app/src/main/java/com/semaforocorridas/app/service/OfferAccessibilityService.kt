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
 * - Lê tanto a janela principal quanto janelas flutuantes/modais da Uber e da 99
 *   usando flagRetrieveInteractiveWindows + windows + rootInActiveWindow + event.source.
 * - Sem Foreground Service, sem polling, sem GPS, sem rede, sem cliques automáticos.
 * - Debounce (280ms no XML + 250ms interno) e saída rápida (early-exit) sem padrão "R$".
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
        DiagnosticStore.setServiceConnected(true)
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

        val config = currentConfig
        val eventPkg = event.packageName?.toString()
        val isWindowsChanged = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED

        // Ignora imediatamente eventos de apps não monitorados (exceto TYPE_WINDOWS_CHANGED,
        // que vem com packageName == null quando uma janela flutuante aparece/desaparece)
        if (!isWindowsChanged && (eventPkg == null || eventPkg !in config.monitoredPackages)) {
            return
        }

        // Debounce interno de 250ms para manter a CPU ociosa durante animações do mapa
        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessedElapsedMs < DEBOUNCE_MS) {
            return
        }
        lastProcessedElapsedMs = now

        val extracted = extractFromMonitoredWindows(event, config.monitoredPackages)
        if (extracted == null) {
            if (overlayManager.isShowing()) {
                overlayManager.hide()
                lastOfferFingerprint = null
            }
            return
        }

        val (detectedPkg, rawTexts) = extracted
        DiagnosticStore.recordEventHeartbeat(detectedPkg)

        val hasMonetary = TextNormalizer.containsMonetarySignal(rawTexts)

        // Saída rápida (early-exit): sem "R$" na tela, encerra imediatamente.
        // Se o Modo Diagnóstico estiver ligado, registra a amostra em RAM para depuração.
        if (!hasMonetary) {
            if (config.diagnosticModeEnabled && rawTexts.isNotEmpty()) {
                DiagnosticStore.record(
                    packageName = detectedPkg,
                    hasMonetarySignal = false,
                    rawLines = rawTexts,
                    mergedLines = emptyList(),
                    parseSummary = "Sem padrão R$ na janela lida"
                )
            }
            if (overlayManager.isShowing()) {
                overlayManager.hide()
                lastOfferFingerprint = null
            }
            return
        }

        val parsed = OfferParserDispatcher.parse(detectedPkg, rawTexts)
        val merged = if (config.diagnosticModeEnabled) {
            TextNormalizer.mergeFragmentedNodes(rawTexts)
        } else {
            emptyList()
        }

        if (parsed == null) {
            if (config.diagnosticModeEnabled) {
                DiagnosticStore.record(
                    packageName = detectedPkg,
                    hasMonetarySignal = true,
                    rawLines = rawTexts,
                    mergedLines = merged,
                    parseSummary = "R$ detectado, mas nenhuma oferta identificada"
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
                packageName = detectedPkg,
                hasMonetarySignal = true,
                rawLines = rawTexts,
                mergedLines = merged,
                parseSummary = summary
            )
        }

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
        DiagnosticStore.setServiceConnected(false)
        if (::overlayManager.isInitialized) {
            overlayManager.hide()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * Varre todas as janelas interativas visíveis pertencentes aos pacotes monitorados
     * (cobre cards flutuantes/modais da Uber e 99), com fallback para rootInActiveWindow e event.source.
     * Prioriza a janela que contiver padrão monetário "R$".
     */
    private fun extractFromMonitoredWindows(
        event: AccessibilityEvent,
        monitoredPackages: Set<String>
    ): Pair<String, List<String>>? {
        var bestFallback: Pair<String, List<String>>? = null

        // 1. Varre todas as janelas interativas (essencial para cards flutuantes da Uber/99)
        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }

        if (!windowList.isNullOrEmpty()) {
            for (win in windowList) {
                val root = win.root ?: continue
                try {
                    val pkg = root.packageName?.toString()
                    if (pkg != null && pkg in monitoredPackages) {
                        val texts = mutableListOf<String>()
                        collectTextsSafely(root, texts, depth = 0)
                        if (texts.isNotEmpty()) {
                            if (TextNormalizer.containsMonetarySignal(texts)) {
                                return pkg to texts
                            }
                            if (bestFallback == null || texts.size > bestFallback.second.size) {
                                bestFallback = pkg to texts
                            }
                        }
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        // 2. Fallback: rootInActiveWindow
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            try {
                val pkg = activeRoot.packageName?.toString()
                if (pkg != null && pkg in monitoredPackages) {
                    val texts = mutableListOf<String>()
                    collectTextsSafely(activeRoot, texts, depth = 0)
                    if (texts.isNotEmpty()) {
                        if (TextNormalizer.containsMonetarySignal(texts)) {
                            return pkg to texts
                        }
                        if (bestFallback == null) {
                            bestFallback = pkg to texts
                        }
                    }
                }
            } finally {
                safeRecycle(activeRoot)
            }
        }

        // 3. Fallback: event.source (subindo até a raiz da janela do evento)
        val source = event.source
        if (source != null) {
            var current: AccessibilityNodeInfo? = source
            try {
                var steps = 0
                while (current != null && steps < 16) {
                    val parent = current.parent ?: break
                    if (current !== source) safeRecycle(current)
                    current = parent
                    steps++
                }
                val rootNode = current
                val pkg = rootNode?.packageName?.toString() ?: event.packageName?.toString()
                if (rootNode != null && pkg != null && pkg in monitoredPackages) {
                    val texts = mutableListOf<String>()
                    collectTextsSafely(rootNode, texts, depth = 0)
                    if (texts.isNotEmpty()) {
                        if (TextNormalizer.containsMonetarySignal(texts)) {
                            return pkg to texts
                        }
                        if (bestFallback == null) {
                            bestFallback = pkg to texts
                        }
                    }
                }
            } finally {
                if (current !== source) safeRecycle(current)
                safeRecycle(source)
            }
        }

        return bestFallback
    }

    private fun applyMonitoredPackages(packages: Set<String>) {
        val info: AccessibilityServiceInfo = serviceInfo ?: return
        info.packageNames = if (packages.isEmpty()) {
            PricingConfig.DEFAULT_MONITORED_PACKAGES.toTypedArray()
        } else {
            packages.toTypedArray()
        }
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED
        info.flags = AccessibilityServiceInfo.DEFAULT or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        info.notificationTimeout = 280L
        serviceInfo = info
    }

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
            }
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 250L
        private const val MAX_TREE_DEPTH = 28
        private const val MAX_NODES = 180
    }
}
