package com.semaforocorridas.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.semaforocorridas.app.data.DiagnosticStore
import com.semaforocorridas.app.data.UserPreferencesRepository
import com.semaforocorridas.app.domain.EvaluationResult
import com.semaforocorridas.app.domain.PricingConfig
import com.semaforocorridas.app.domain.RideCalculator
import com.semaforocorridas.app.domain.TrafficLight
import com.semaforocorridas.app.overlay.OverlayManager
import com.semaforocorridas.app.parser.OfferParserDispatcher
import com.semaforocorridas.app.service.OfferAccessibilityService
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF22C55E),
                    secondary = Color(0xFFF59E0B),
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF1E293B)
                )
            ) {
                MainScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val prefsRepo = remember { UserPreferencesRepository(context.applicationContext) }
    val overlayManager = remember { OverlayManager(context.applicationContext) }

    val savedConfig by prefsRepo.configFlow.collectAsState(initial = PricingConfig())
    val lastDump by DiagnosticStore.lastDump.collectAsState()
    val serviceConnected by DiagnosticStore.isServiceConnected.collectAsState()
    val eventsCount by DiagnosticStore.eventsReceivedCount.collectAsState()
    val lastSeenPkg by DiagnosticStore.lastSeenPackage.collectAsState()
    val recentPkgs by DiagnosticStore.recentPackages.collectAsState()

    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccessibilityPerm by remember { mutableStateOf(isAccessibilityServiceEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPerm = Settings.canDrawOverlays(context)
                hasAccessibilityPerm = isAccessibilityServiceEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Estados editáveis dos parâmetros
    var costPerKmText by remember { mutableStateOf("0,45") }
    var bufferMinText by remember { mutableStateOf("2") }
    var greenHourlyText by remember { mutableStateOf("35") }
    var yellowHourlyText by remember { mutableStateOf("25") }
    var minPerKmText by remember { mutableStateOf("1,20") }
    var maxPickupText by remember { mutableStateOf("3,5") }
    var minRatingText by remember { mutableStateOf("4,70") }
    var timeoutSecText by remember { mutableStateOf("15") }
    var customPkgText by remember { mutableStateOf("") }

    LaunchedEffect(savedConfig) {
        costPerKmText = formatNum(savedConfig.costPerKmBrl)
        bufferMinText = formatNum(savedConfig.extraBufferMinutes, decimals = 0)
        greenHourlyText = formatNum(savedConfig.greenHourlyTargetBrl, decimals = 0)
        yellowHourlyText = formatNum(savedConfig.yellowHourlyTargetBrl, decimals = 0)
        minPerKmText = formatNum(savedConfig.minNetPerKmBrl)
        maxPickupText = formatNum(savedConfig.maxPickupDistanceKm, decimals = 1)
        minRatingText = formatNum(savedConfig.minPassengerRating)
        timeoutSecText = savedConfig.overlayTimeoutSeconds.toString()
    }

    // Estados do Simulador de Teste
    var simPackage by remember { mutableStateOf("com.ubercab.driver") }
    var simText by remember { mutableStateOf(PRESET_UBER_REAL) }
    var simResult by remember { mutableStateOf<EvaluationResult?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Semáforo Corridas", fontWeight = FontWeight.Bold)
                        Text(
                            "100% offline • Uber & 99",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. STATUS DAS PERMISSÕES
            SectionCard(title = "1. Permissões Obrigatórias") {
                PermissionStatusRow(
                    label = "Overlay Flutuante",
                    granted = hasOverlayPerm,
                    actionLabel = "Ativar",
                    onAction = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        context.startActivity(intent)
                    }
                )
                Spacer(Modifier.height(8.dp))
                PermissionStatusRow(
                    label = "Serviço de Acessibilidade",
                    granted = hasAccessibilityPerm,
                    actionLabel = "Configurar",
                    onAction = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
                if (!hasAccessibilityPerm) {
                    Text(
                        text = "Android 13+: se o botão estiver bloqueado, abra Informações do app > ⋮ > Permitir configurações restritas.",
                        fontSize = 12.sp,
                        color = Color(0xFFFBBF24),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }

            // 2. PARÂMETROS DE CÁLCULO
            SectionCard(title = "2. Metas e Custos Operacionais") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Custo R$/km", costPerKmText, { costPerKmText = it }, Modifier.weight(1f))
                    NumberField("Buffer (min)", bufferMinText, { bufferMinText = it }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Verde ≥ R$/h", greenHourlyText, { greenHourlyText = it }, Modifier.weight(1f))
                    NumberField("Amarelo ≥ R$/h", yellowHourlyText, { yellowHourlyText = it }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Piso R$/km", minPerKmText, { minPerKmText = it }, Modifier.weight(1f))
                    NumberField("Máx. Emb. (km)", maxPickupText, { maxPickupText = it }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Nota mínima", minRatingText, { minRatingText = it }, Modifier.weight(1f))
                    NumberField("Timeout (seg)", timeoutSecText, { timeoutSecText = it }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val updated = savedConfig.copy(
                            costPerKmBrl = parseDoubleField(costPerKmText, savedConfig.costPerKmBrl),
                            extraBufferMinutes = parseDoubleField(bufferMinText, savedConfig.extraBufferMinutes),
                            greenHourlyTargetBrl = parseDoubleField(greenHourlyText, savedConfig.greenHourlyTargetBrl),
                            yellowHourlyTargetBrl = parseDoubleField(yellowHourlyText, savedConfig.yellowHourlyTargetBrl),
                            minNetPerKmBrl = parseDoubleField(minPerKmText, savedConfig.minNetPerKmBrl),
                            maxPickupDistanceKm = parseDoubleField(maxPickupText, savedConfig.maxPickupDistanceKm),
                            minPassengerRating = parseDoubleField(minRatingText, savedConfig.minPassengerRating),
                            overlayTimeoutSeconds = timeoutSecText.trim().toIntOrNull()?.coerceIn(3, 60)
                                ?: savedConfig.overlayTimeoutSeconds
                        )
                        scope.launch {
                            prefsRepo.saveConfig(updated)
                            Toast.makeText(context, "Parâmetros salvos!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Salvar Parâmetros")
                }
            }

            // 3. PACOTES MONITORADOS (UBER E 99)
            SectionCard(title = "3. Pacotes Monitorados") {
                val allKnown = remember(savedConfig.monitoredPackages) {
                    (PricingConfig.DEFAULT_MONITORED_PACKAGES + savedConfig.monitoredPackages).sorted()
                }
                allKnown.forEach { pkg ->
                    val checked = pkg in savedConfig.monitoredPackages
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                val next = savedConfig.monitoredPackages.toMutableSet()
                                if (isChecked) next.add(pkg) else next.remove(pkg)
                                scope.launch { prefsRepo.updateMonitoredPackages(next) }
                            }
                        )
                        Text(pkg, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = customPkgText,
                        onValueChange = { customPkgText = it },
                        label = { Text("Adicionar pacote (ex.: com.didi...)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            val cleanPkg = customPkgText.trim()
                            if (cleanPkg.contains(".") && cleanPkg.length >= 5) {
                                val next = savedConfig.monitoredPackages + cleanPkg
                                scope.launch {
                                    prefsRepo.updateMonitoredPackages(next)
                                    customPkgText = ""
                                    Toast.makeText(context, "Pacote adicionado", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) {
                        Text("Add")
                    }
                }
            }

            // 4. SIMULADOR DE TESTE
            SectionCard(title = "4. Simulador de Teste (Overlay + Parser)") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = simPackage == "com.ubercab.driver",
                        onClick = {
                            simPackage = "com.ubercab.driver"
                            simText = PRESET_UBER_REAL
                        },
                        label = { Text("Uber (Print)") }
                    )
                    FilterChip(
                        selected = simPackage == "com.app99.driver",
                        onClick = {
                            simPackage = "com.app99.driver"
                            simText = PRESET_99_REAL
                        },
                        label = { Text("99 (Print)") }
                    )
                    FilterChip(
                        selected = simPackage == "com.generic.test",
                        onClick = {
                            simPackage = "com.generic.test"
                            simText = PRESET_PARTIAL
                        },
                        label = { Text("Parcial") }
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = simText,
                    onValueChange = { simText = it },
                    label = { Text("Textos simulados da tela (1 nó por linha)") },
                    minLines = 5,
                    maxLines = 9,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val lines = simText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            val parsed = OfferParserDispatcher.parse(simPackage, lines)
                            if (parsed == null) {
                                Toast.makeText(context, "Nenhum padrão monetário R$ encontrado.", Toast.LENGTH_SHORT).show()
                            } else {
                                val eval = RideCalculator.evaluate(parsed, savedConfig)
                                simResult = eval
                                if (overlayManager.canDrawOverlays()) {
                                    overlayManager.show(eval, savedConfig.overlayTimeoutSeconds)
                                } else {
                                    Toast.makeText(
                                        context,
                                        "Calculado! Ative a permissão de Overlay para vê-lo flutuando.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Testar + Exibir Overlay")
                    }
                    OutlinedButton(onClick = { overlayManager.hide() }) {
                        Text("Fechar")
                    }
                }

                simResult?.let { res ->
                    Spacer(Modifier.height(10.dp))
                    SimulationResultBanner(res)
                }
            }

            // 5. MODO DIAGNÓSTICO (SOMENTE EM MEMÓRIA)
            SectionCard(title = "5. Modo Diagnóstico (Somente RAM)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Capturar última árvore lida", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Desligado por padrão. Mantém apenas o último dump em memória.",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = savedConfig.diagnosticModeEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                prefsRepo.setDiagnosticMode(enabled)
                                if (!enabled) DiagnosticStore.clear()
                            }
                        }
                    )
                }

                if (savedConfig.diagnosticModeEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Descobrir pacote da 99 (temporário)", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(
                                "Ligue só para abrir a 99 e descobrir o ID exato dela; depois desligue.",
                                fontSize = 11.sp,
                                color = Color(0xFFFBBF24)
                            )
                        }
                        Switch(
                            checked = savedConfig.discoverAnyPackageTemp,
                            onCheckedChange = { enabled ->
                                scope.launch { prefsRepo.setDiscoverAnyPackage(enabled) }
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Serviço conectado: ${if (serviceConnected) "SIM" else "NÃO"} • Eventos lidos: $eventsCount" +
                            (lastSeenPkg?.let { "\nÚltimo pacote: $it" } ?: ""),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (serviceConnected) Color(0xFF86EFAC) else Color(0xFFFCA5A5)
                    )
                    val newPkgs = recentPkgs.filter { it !in savedConfig.monitoredPackages }
                    if (newPkgs.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        newPkgs.forEach { pkgToAdd ->
                            Button(
                                onClick = {
                                    scope.launch {
                                        prefsRepo.updateMonitoredPackages(savedConfig.monitoredPackages + pkgToAdd)
                                        prefsRepo.setDiscoverAnyPackage(false)
                                        Toast.makeText(context, "Pacote $pkgToAdd adicionado!", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            ) {
                                Text("Adicionar $pkgToAdd à lista", fontSize = 12.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    val dump = lastDump
                    if (dump == null) {
                        Text(
                            "Aguardando próxima tela da Uber ou 99...",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    } else {
                        Text(
                            "${dump.timestamp} • ${dump.packageName}\n${dump.parseSummary}",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFE2E8F0)
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText("Dump Semáforo Corridas", dump.formatForClipboard())
                                    )
                                    Toast.makeText(context, "Último dump copiado!", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copiar último dump")
                            }
                            OutlinedButton(onClick = { DiagnosticStore.clear() }) {
                                Text("Limpar")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color(0xFFF8FAFC))
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(label, fontWeight = FontWeight.Medium)
            Text(
                text = if (granted) "Ativo" else "Pendente",
                fontSize = 12.sp,
                color = if (granted) Color(0xFF22C55E) else Color(0xFFEF4444)
            )
        }
        OutlinedButton(onClick = onAction) {
            Text(if (granted) "Revisar" else actionLabel)
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

@Composable
private fun SimulationResultBanner(res: EvaluationResult) {
    val bg = when (res.light) {
        TrafficLight.GREEN -> Color(0xFF14532D)
        TrafficLight.YELLOW -> Color(0xFF78350F)
        TrafficLight.RED -> Color(0xFF7F1D1D)
        TrafficLight.NEUTRAL -> Color(0xFF334155)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(10.dp))
            .padding(12.dp)
    ) {
        val header = buildString {
            append("${res.platform.displayName} • ${res.light}")
            if (!res.reason.isNullOrBlank()) append(" (${res.reason})")
        }
        Text(header, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
        if (!res.isPartialRead) {
            Text(
                String.format(
                    Locale("pt", "BR"),
                    "R$ %.2f/h • R$ %.2f/km • Lucro R$ %.2f",
                    res.netPerHourBrl,
                    res.netPerKmBrl,
                    res.netProfitBrl
                ),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = Color.White
            )
            Text(
                String.format(
                    Locale("pt", "BR"),
                    "Bruto R$ %.2f • %.1f km totais • %.0f min c/ buffer",
                    res.grossFareBrl,
                    res.totalDistanceKm,
                    res.totalMinutes
                ),
                fontSize = 12.sp,
                color = Color(0xFFE2E8F0)
            )
        }
    }
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = ComponentName(context, OfferAccessibilityService::class.java).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun parseDoubleField(raw: String, fallback: Double): Double {
    return raw.trim().replace(",", ".").toDoubleOrNull()?.coerceAtLeast(0.0) ?: fallback
}

private fun formatNum(value: Double, decimals: Int = 2): String {
    return String.format(Locale("pt", "BR"), "%.${decimals}f", value)
}

private val PRESET_UBER_REAL = """
    Moto
    Exclusivo
    R$ 22,05
    Est. de R$1,38/km
    4,82 (214)
    Verificado
    +R$ 3,25 incluído
    9 min (3.9 km)
    Rua Rosa Caride, Porto Novo, São Gonçalo
    19 minutos (12.1 km)
    R. Pinheiro Chagas, 737, Coelho, São Gonçalo
    Aceitar
""".trimIndent()

private val PRESET_99_REAL = """
    Moto
    R$58,10
    2,5x
    R$2,76/km
    0% de Taxa99 semanal
    R$0,94 Tarifa base dinâmica incl.
    4,96 • 657 corridas
    Perfil Essencial
    5 min (2,3 km)
    Sky, Mutua
    19 min (18,8 km)
    Rua Rufino Adam Saens, 344, Viçoso Jardim
    Aceitar
""".trimIndent()

private val PRESET_PARTIAL = """
    Moto
    R$ 12,00
    Aceitar
""".trimIndent()
