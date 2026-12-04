package com.semaforocorridas.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticDump(
    val timestamp: String,
    val packageName: String,
    val hasMonetarySignal: Boolean,
    val rawLines: List<String>,
    val mergedLines: List<String>,
    val parseSummary: String
) {
    fun formatForClipboard(): String = buildString {
        appendLine("=== SEMÁFORO CORRIDAS v1.0.4 · DUMP DIAGNÓSTICO ===")
        appendLine("Horário: $timestamp")
        appendLine("Pacote: $packageName")
        appendLine("Contém R$: $hasMonetarySignal")
        appendLine("Resumo Parser: $parseSummary")
        appendLine()
        appendLine("--- Nós Brutos (${rawLines.size}) ---")
        rawLines.forEachIndexed { idx, line -> appendLine("[$idx] $line") }
        appendLine()
        appendLine("--- Nós Normalizados (${mergedLines.size}) ---")
        mergedLines.forEachIndexed { idx, line -> appendLine("[$idx] $line") }
    }
}

object DiagnosticStore {
    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val _eventsReceivedCount = MutableStateFlow(0)
    val eventsReceivedCount: StateFlow<Int> = _eventsReceivedCount.asStateFlow()

    private val _lastSeenPackage = MutableStateFlow<String?>(null)
    val lastSeenPackage: StateFlow<String?> = _lastSeenPackage.asStateFlow()

    private val _recentPackages = MutableStateFlow<List<String>>(emptyList())
    val recentPackages: StateFlow<List<String>> = _recentPackages.asStateFlow()

    private val _lastDump = MutableStateFlow<DiagnosticDump?>(null)
    val lastDump: StateFlow<DiagnosticDump?> = _lastDump.asStateFlow()

    @Volatile
    private var lastOfferDumpTimeMs: Long = 0L

    fun setServiceConnected(connected: Boolean) {
        _isServiceConnected.value = connected
    }

    fun recordEventHeartbeat(packageName: String) {
        _eventsReceivedCount.value = _eventsReceivedCount.value + 1
        _lastSeenPackage.value = packageName
        val current = _recentPackages.value.toMutableList()
        current.remove(packageName)
        current.add(0, packageName)
        _recentPackages.value = current.take(6)
    }

    fun record(
        packageName: String,
        hasMonetarySignal: Boolean,
        isOfferCandidate: Boolean,
        rawLines: List<String>,
        mergedLines: List<String>,
        parseSummary: String
    ) {
        val now = System.currentTimeMillis()
        // Protege o último dump de oferta real por 45s para não ser sobrescrito ao trocar de tela
        if (!isOfferCandidate && (now - lastOfferDumpTimeMs) < 45_000L) {
            return
        }
        if (isOfferCandidate) {
            lastOfferDumpTimeMs = now
        }

        val formatter = SimpleDateFormat("HH:mm:ss", Locale("pt", "BR"))
        _lastDump.value = DiagnosticDump(
            timestamp = formatter.format(Date(now)),
            packageName = packageName,
            hasMonetarySignal = hasMonetarySignal,
            rawLines = rawLines.take(200),
            mergedLines = mergedLines.take(200),
            parseSummary = parseSummary
        )
    }

    fun clear() {
        _lastDump.value = null
        _recentPackages.value = emptyList()
        lastOfferDumpTimeMs = 0L
    }
}
