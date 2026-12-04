package com.semaforocorridas.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serviço de Acessibilidade híbrido 100% offline e orientado a eventos:
 * 1. Tenta primeiro ler a Árvore de Acessibilidade (custo zero de CPU).
 * 2. Quando a 99 ou a Uber blindam o card da corrida (como "1 corrida(s) nas opções de corridas"
 *    sem expor R$/km/min na árvore), dispara sob demanda 1 único AccessibilityService.takeScreenshot
 *    (Android 11+, SEM MediaProjection e SEM loop) recortando a área do card e roda ML Kit OCR offline.
 */
class OfferAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefsRepo: UserPreferencesRepository
    private lateinit var overlayManager: OverlayManager
    private lateinit var textRecognizer: TextRecognizer

    @Volatile
    private var currentConfig: PricingConfig = PricingConfig()

    private var lastProcessedElapsedMs: Long = 0L
    private var lastOcrElapsedMs: Long = 0L
    private var lastOfferFingerprint: String? = null
    private val ocrInFlight = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        DiagnosticStore.setServiceConnected(true)
        prefsRepo = UserPreferencesRepository(applicationContext)
        overlayManager = OverlayManager(applicationContext)
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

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
        val isWindowTransition = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED

        if (isIgnoredSystemOrLauncher(eventPkg)) return

        if (!discoverAny && !isWindowTransition && (eventPkg == null || eventPkg !in config.monitoredPackages)) {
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

        // Passo 1: tenta leitura direta via Árvore de Acessibilidade (custo zero)
        val parsedDirect = OfferParserDispatcher.parse(detectedPkg, rawTexts)
        if (parsedDirect != null && parsedDirect.hasValidFare && parsedDirect.totalDistanceKm > 0.0 && parsedDirect.totalTripMinutesWithoutBuffer > 0.0) {
            handleParsedOffer(detectedPkg, rawTexts, parsedDirect, config, sourceTag = "Árvore")
            return
        }

        // Passo 2: se a árvore veio blindada (ex.: 99 exibindo "1 corrida(s) nas opções de corridas"
        // ou Uber abrindo modal sem expor os nós), aciona fallback OCR offline sob demanda (1 frame)
        if (shouldTriggerOnDemandOcr(detectedPkg, rawTexts, isWindowTransition, now)) {
            triggerOnDemandOcr(detectedPkg, config)
            return
        }

        // Registra diagnóstico se ativo (sem sobrescrever oferta recente)
        if (config.diagnosticModeEnabled && rawTexts.isNotEmpty()) {
            val hasMonetary = TextNormalizer.containsMonetarySignal(rawTexts)
            DiagnosticStore.record(
                packageName = detectedPkg,
                hasMonetarySignal = hasMonetary,
                isOfferCandidate = false,
                rawLines = rawTexts,
                mergedLines = if (hasMonetary) TextNormalizer.mergeFragmentedNodes(rawTexts) else emptyList(),
                parseSummary = if (hasMonetary) "Tela com R$ ignorada (sem oferta completa)" else "Sem padrão R$ na tela lida"
            )
        }
    }

    private fun shouldTriggerOnDemandOcr(
        pkg: String,
        rawTexts: List<String>,
        isWindowTransition: Boolean,
        nowElapsedMs: Long
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (ocrInFlight.get()) return false
        if (nowElapsedMs - lastOcrElapsedMs < OCR_COOLDOWN_MS) return false

        val joinedLower = rawTexts.joinToString(" ").lowercase()

        // Nunca dispara OCR se o motorista estiver offline na tela inicial
        if (joinedLower.contains("você está offline") || joinedLower.contains("voce esta offline")) {
            return false
        }

        // Gatilhos específicos da 99 (ex.: dump real "Toque para selecionar uma" / "1 corrida(s) nas opções de corridas")
        val has99OfferHint = joinedLower.contains("opções de corridas") ||
            joinedLower.contains("opcoes de corridas") ||
            joinedLower.contains("corrida(s)") ||
            joinedLower.contains("toque para selecionar") ||
            joinedLower.contains("não afeta") ||
            joinedLower.contains("nao afeta") ||
            joinedLower.contains("aceitar")

        if (has99OfferHint) return true

        // Gatilhos de abertura de modal/card na Uber ou na 99
        val is99Pkg = pkg.contains("99", ignoreCase = true) || pkg.contains("didi", ignoreCase = true)
        if (isWindowTransition && (is99Pkg || rawTexts.size <= 20)) {
            return true
        }

        return false
    }

    private fun triggerOnDemandOcr(pkg: String, config: PricingConfig) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!ocrInFlight.compareAndSet(false, true)) return
        lastOcrElapsedMs = SystemClock.elapsedRealtime()

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val softwareBitmap = try {
                            val hb = screenshot.hardwareBuffer
                            val cs = screenshot.colorSpace
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hb, cs)
                                hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hb.close()
                            }
                        } catch (_: Exception) {
                            null
                        }

                        if (softwareBitmap == null) {
                            ocrInFlight.set(false)
                            return
                        }

                        // Recorta apenas os 68% inferiores da tela (área do card de oferta na Uber e 99),
                        // ignorando a barra de status e o topo do mapa para OCR mais rápido e sem ruído.
                        val cropTop = (softwareBitmap.height * 0.32f).toInt().coerceIn(0, softwareBitmap.height - 1)
                        val cropHeight = (softwareBitmap.height - cropTop).coerceAtLeast(1)
                        val croppedBitmap = try {
                            Bitmap.createBitmap(softwareBitmap, 0, cropTop, softwareBitmap.width, cropHeight)
                        } catch (_: Exception) {
                            softwareBitmap
                        }
                        if (croppedBitmap !== softwareBitmap) {
                            softwareBitmap.recycle()
                        }

                        val inputImage = InputImage.fromBitmap(croppedBitmap, 0)
                        textRecognizer.process(inputImage)
                            .addOnSuccessListener { visionText ->
                                val ocrLines = visionText.textBlocks
                                    .flatMap { it.lines }
                                    .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                                    .map { it.text.trim() }
                                    .filter { it.isNotEmpty() }

                                val parsed = OfferParserDispatcher.parse(pkg, ocrLines)
                                if (parsed != null) {
                                    handleParsedOffer(pkg, ocrLines, parsed, config, sourceTag = "OCR")
                                } else if (config.diagnosticModeEnabled && ocrLines.isNotEmpty()) {
                                    val hasR = TextNormalizer.containsMonetarySignal(ocrLines)
                                    DiagnosticStore.record(
                                        packageName = "$pkg [OCR]",
                                        hasMonetarySignal = hasR,
                                        isOfferCandidate = false,
                                        rawLines = ocrLines,
                                        mergedLines = if (hasR) TextNormalizer.mergeFragmentedNodes(ocrLines) else emptyList(),
                                        parseSummary = "[OCR] Sem oferta completa na tela"
                                    )
                                }
                            }
                            .addOnFailureListener { err ->
                                if (config.diagnosticModeEnabled) {
                                    DiagnosticStore.record(
                                        packageName = "$pkg [OCR]",
                                        hasMonetarySignal = false,
                                        isOfferCandidate = false,
                                        rawLines = listOf("Erro OCR: ${err.message}"),
                                        mergedLines = emptyList(),
                                        parseSummary = "Falha no OCR local"
                                    )
                                }
                            }
                            .addOnCompleteListener {
                                croppedBitmap.recycle()
                                ocrInFlight.set(false)
                            }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (config.diagnosticModeEnabled) {
                            DiagnosticStore.record(
                                packageName = "$pkg [OCR]",
                                hasMonetarySignal = false,
                                isOfferCandidate = false,
                                rawLines = listOf("takeScreenshot errorCode=$errorCode"),
                                mergedLines = emptyList(),
                                parseSummary = "Captura sob demanda falhou (código $errorCode)"
                            )
                        }
                        ocrInFlight.set(false)
                    }
                }
            )
        } catch (_: Exception) {
            ocrInFlight.set(false)
        }
    }

    private fun handleParsedOffer(
        pkg: String,
        rawLines: List<String>,
        parsed: com.semaforocorridas.app.domain.ParsedOffer,
        config: PricingConfig,
        sourceTag: String
    ) {
        val evaluation = RideCalculator.evaluate(parsed, config)

        if (config.diagnosticModeEnabled) {
            val summary = if (evaluation.isPartialRead) {
                "[$sourceTag] Leitura parcial (fare=${parsed.offerAmountBrl}, km=${parsed.totalDistanceKm}, min=${parsed.totalTripMinutesWithoutBuffer})"
            } else {
                "[$sourceTag] ${evaluation.platform.displayName} | ${evaluation.light} | R$%.2f/h | R$%.2f/km | Lucro R$%.2f"
                    .format(evaluation.netPerHourBrl, evaluation.netPerKmBrl, evaluation.netProfitBrl)
            }
            DiagnosticStore.record(
                packageName = "$pkg [$sourceTag]",
                hasMonetarySignal = true,
                isOfferCandidate = true,
                rawLines = rawLines,
                mergedLines = TextNormalizer.mergeFragmentedNodes(rawLines),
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
        if (::textRecognizer.isInitialized) {
            textRecognizer.close()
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

        for ((pkg, texts) in textsByPkg) {
            val merged = TextNormalizer.mergeFragmentedNodes(texts)
            if (TextNormalizer.isLikelyOfferScreen(merged)) {
                return pkg to texts
            }
        }
        for ((pkg, texts) in textsByPkg) {
            if (TextNormalizer.containsMonetarySignal(texts)) {
                return pkg to texts
            }
        }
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
        private const val OCR_COOLDOWN_MS = 2000L
        private const val MAX_TREE_DEPTH = 36
        private const val MAX_NODES = 500
    }
}
