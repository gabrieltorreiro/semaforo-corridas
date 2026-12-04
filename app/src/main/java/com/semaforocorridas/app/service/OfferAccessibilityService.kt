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
                applyServiceFilter(config)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val config = currentConfig
        val discoverAny = config.diagnosticModeEnabled && config.discoverAnyPackageTemp
        val eventPkg = event.packageName?.toString()
        val isWindowsChanged = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED

        if (isIgnoredSystemOrLauncher(eventPkg)) return

        if (!discoverAny && !isWindowsChanged && (eventPkg == null || eventPkg !in config.monitoredPackages)) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessedElapsedMs < DEBOUNCE_MS) {
            return
        }
        lastProcessedElapsedMs = now

        val extracted = extractCombinedFromWindows(event, config.monitoredPackages, discoverAny)
        if (extracted == null) {
            if (overlayManager.isShowing()) {
                overlayManager.hide()
                lastOfferFingerprint = null
            }
            return
        }

        val (detectedPkg, rawTexts) = extracted
        DiagnosticStore.recordEventHeartbeat(detectedPkg)

        if (discoverAny && detectedPkg !in config.monitoredPackages) {
            DiagnosticStore.record(
                packageName = detectedPkg,
                hasMonetarySignal = TextNormalizer.containsMonetarySignal(rawTexts),
                isOfferCandidate = false,
                rawLines = rawTexts,
                mergedLines = emptyList(),
                parseSummary = "Pacote descoberto (toque em Adicionar para monitorar)"
            )
            return
        }

        val hasMonetary = TextNormalizer.containsMonetarySignal(rawTexts)
        if (!hasMonetary) {
            if (config.diagnosticModeEnabled && rawTexts.isNotEmpty()) {
                DiagnosticStore.record(
                    packageName = detectedPkg,
                    hasMonetarySignal = false,
                    isOfferCandidate = false,
                    rawLines = rawTexts,
                    mergedLines = emptyList(),
                    parseSummary = "Sem padrão R$ na tela lida"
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
                    isOfferCandidate = false,
                    rawLines = rawTexts,
                    mergedLines = merged,
                    parseSummary = "Tela com R$ ignorada (sem botão Aceitar ou trechos km/min)"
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
                isOfferCandidate = true,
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

    private fun isIgnoredSystemOrLauncher(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val l = pkg.lowercase()
        return pkg.startsWith(applicationContext.packageName) ||
            l == "com.android.systemui" ||
            l == "android" ||
            l.contains("launcher") ||
            l.contains("trebuchet") ||
            l.contains("miui.home") ||
            l.contains("quicksearchbox") ||
            l.contains("inputmethod") ||
            l.contains("gboard")
    }

    /**
     * Combina os textos de TODAS as janelas visíveis de cada pacote permitido (ordenadas da camada
     * mais alta para a mais baixa), priorizando o pacote que contiver uma oferta real (R$ + Aceitar/trechos).
     * Isso evita que o mapa ("R$ 0,00") mascare o card flutuante da corrida.
     */
    private fun extractCombinedFromWindows(
        event: AccessibilityEvent,
        monitoredPackages: Set<String>,
        discoverAny: Boolean
    ): Pair<String, List<String>>? {
        fun isAllowed(pkg: String?): Boolean {
            if (pkg.isNullOrBlank() || isIgnoredSystemOrLauncher(pkg)) return false
            return discoverAny || pkg in monitoredPackages
        }

        val textsByPkg = LinkedHashMap<String, MutableList<String>>()

        // 1. Todas as janelas interativas visíveis (topo -> fundo)
        val sortedWindows = try {
            windows?.sortedByDescending { it.layer }
        } catch (_: Exception) {
            null
        }

        if (!sortedWindows.isNullOrEmpty()) {
            for (win in sortedWindows) {
                val root = win.root ?: continue
                try {
                    val pkg = root.packageName?.toString()
                    if (isAllowed(pkg)) {
                        val bucket = textsByPkg.getOrPut(pkg!!) { mutableListOf() }
                        collectTextsSafely(root, bucket, depth = 0)
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        // 2. Fallback: rootInActiveWindow se ainda não coletado
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            try {
                val pkg = activeRoot.packageName?.toString()
                if (isAllowed(pkg) && textsByPkg[pkg].isNullOrEmpty()) {
                    val bucket = textsByPkg.getOrPut(pkg!!) { mutableListOf() }
                    collectTextsSafely(activeRoot, bucket, depth = 0)
                }
            } finally {
                safeRecycle(activeRoot)
            }
        }

        // 3. Fallback: event.source
        if (textsByPkg.isEmpty()) {
            val source = event.source
            if (source != null) {
                var current: AccessibilityNodeInfo? = source
                try {
                    var steps = 0
                    while (current != null && steps < 20) {
                        val parent = current.parent ?: break
                        if (current !== source) safeRecycle(current)
                        current = parent
                        steps++
                    }
                    val rootNode = current
                    val pkg = rootNode?.packageName?.toString() ?: event.packageName?.toString()
                    if (rootNode != null && isAllowed(pkg)) {
                        val bucket = textsByPkg.getOrPut(pkg!!) { mutableListOf() }
                        collectTextsSafely(rootNode, bucket, depth = 0)
                    }
                } finally {
                    if (current !== source) safeRecycle(current)
                    safeRecycle(source)
                }
            }
        }

        if (textsByPkg.isEmpty()) return null

        // Prioridade 1: pacote com tela de oferta real (R$ + Aceitar ou trechos km/min)
        for ((pkg, texts) in textsByPkg) {
            val merged = TextNormalizer.mergeFragmentedNodes(texts)
            if (TextNormalizer.isLikelyOfferScreen(merged)) {
                return pkg to texts
            }
        }

        // Prioridade 2: pacote com R$
        for ((pkg, texts) in textsByPkg) {
            if (TextNormalizer.containsMonetarySignal(texts)) {
                return pkg to texts
            }
        }

        // Prioridade 3: primeiro pacote não vazio encontrado
        val first = textsByPkg.entries.firstOrNull { it.value.isNotEmpty() } ?: return null
        return first.key to first.value
    }

    private fun applyServiceFilter(config: PricingConfig) {
        val info: AccessibilityServiceInfo = serviceInfo ?: return
        val discoverAny = config.diagnosticModeEnabled && config.discoverAnyPackageTemp
        info.packageNames = if (discoverAny) {
            null
        } else if (config.monitoredPackages.isEmpty()) {
            PricingConfig.DEFAULT_MONITORED_PACKAGES.toTypedArray()
        } else {
            config.monitoredPackages.toTypedArray()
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
        }
        if (!desc.isNullOrEmpty() && desc != text && out.size < MAX_NODES) {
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
        private const val MAX_TREE_DEPTH = 36
        private const val MAX_NODES = 500
    }
}
