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
    val rawLines: List<String>,
    val mergedLines: List<String>,
    val parseSummary: String
) {
    fun formatForClipboard(): String = buildString {
        appendLine("=== SEMÁFORO CORRIDAS · DUMP DIAGNÓSTICO ===")
        appendLine("Horário: $timestamp")
        appendLine("Pacote: $packageName")
        appendLine("Resumo Parser: $parseSummary")
        appendLine()
        appendLine("--- Nós Brutos (${rawLines.size}) ---")
        rawLines.forEachIndexed { idx, line -> appendLine("[$idx] $line") }
        appendLine()
        appendLine("--- Nós Normalizados (${mergedLines.size}) ---")
        mergedLines.forEachIndexed { idx, line -> appendLine("[$idx] $line") }
    }
}

/**
 * Armazena exclusivamente em memória RAM o último dump da árvore de acessibilidade
 * quando o Modo Diagnóstico está ativo. Nada é gravado em disco ou enviado à rede.
 */
object DiagnosticStore {
    private val _lastDump = MutableStateFlow<DiagnosticDump?>(null)
    val lastDump: StateFlow<DiagnosticDump?> = _lastDump.asStateFlow()

    fun record(
        packageName: String,
        rawLines: List<String>,
        mergedLines: List<String>,
        parseSummary: String
    ) {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale("pt", "BR"))
        _lastDump.value = DiagnosticDump(
            timestamp = formatter.format(Date()),
            packageName = packageName,
            rawLines = rawLines.take(120),
            mergedLines = mergedLines.take(120),
            parseSummary = parseSummary
        )
    }

    fun clear() {
        _lastDump.value = null
    }
}
