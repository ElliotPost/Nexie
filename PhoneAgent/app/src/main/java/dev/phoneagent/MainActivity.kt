package dev.phoneagent

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TabRow(selectedTabIndex = tab) {
            listOf("Agent", "Stats", "Settings").forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        when (tab) { 0 -> AgentTab(); 1 -> StatsTab(); else -> SettingsTab() }
    }
}

@Composable
fun AgentTab() {
    val ctx = LocalContext.current
    val up by AgentState.serviceUp.collectAsState()
    val running by AgentState.running.collectAsState()
    val log by AgentState.log.collectAsState()
    var task by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.animateScrollToItem(log.size - 1) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!up) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Turn on the \"Phone Agent\" accessibility service so it can see and control the screen.")
                    Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Open Accessibility settings") }
                }
            }
        }
        OutlinedTextField(
            value = task, onValueChange = { task = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("What should I do?") }, minLines = 2,
        )
        Button(
            onClick = {
                val svc = AgentService.instance
                if (running) svc?.stop() else if (task.isNotBlank()) svc?.start(task.trim())
            },
            enabled = up, modifier = Modifier.fillMaxWidth(),
        ) { Text(if (running) "Stop" else "Run") }
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(vertical = 2.dp)) }
        }
    }
}

@Composable
fun StatsTab() {
    val ctx = LocalContext.current
    val reader = remember { StatsReader(ctx.applicationContext) }
    val s by produceState<DeviceStats?>(null) { while (true) { value = reader.read(); delay(1000) } }
    val st = s ?: return
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Gauge("Battery", "${st.batteryPct}%" + if (st.charging) " ⚡" else "", st.batteryPct / 100f,
            "${"%.1f".format(st.tempC)} °C · ${"%.2f".format(st.voltageV)} V")
        Gauge("Memory", "${st.ramUsedMb} / ${st.ramTotalMb} MB", st.ramUsedMb.toFloat() / st.ramTotalMb, "RAM in use")
        Gauge("Storage", "${"%.1f".format(st.storageUsedGb)} / ${"%.1f".format(st.storageTotalGb)} GB",
            st.storageUsedGb / st.storageTotalGb, "Internal storage")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Network: ${st.network}", style = MaterialTheme.typography.titleMedium)
                Text("↓ ${st.downKBps} KB/s    ↑ ${st.upKBps} KB/s")
                Spacer(Modifier.height(8.dp))
                Text("Thermal: ${st.thermal}")
                Text("Uptime: ${st.uptime}")
                Text("${st.device} · ${st.android}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun Gauge(title: String, value: String, progress: Float, sub: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(sub, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun SettingsTab() {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf(Prefs.apiKey(ctx)) }
    var model by remember { mutableStateOf(Prefs.model(ctx)) }
    var shots by remember { mutableStateOf(Prefs.screenshots(ctx)) }
    var confirm by remember { mutableStateOf(Prefs.confirmAll(ctx)) }
    var saved by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = key, onValueChange = { key = it; saved = false }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Gemini API key") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
        )
        Text("Get a key at aistudio.google.com/apikey", fontSize = 12.sp)
        OutlinedTextField(
            value = model, onValueChange = { model = it; saved = false }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Model (must support function calling + images)") }, singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = shots, onCheckedChange = { shots = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Send screenshots to Gemini")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = confirm, onCheckedChange = { confirm = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Ask me before every action")
        }
        Button(onClick = { Prefs.save(ctx, key, model, shots, confirm); saved = true }) {
            Text(if (saved) "Saved ✓" else "Save")
        }
        Text(
            "Privacy: while a task runs, the text on your screen (and a screenshot, if enabled) is sent to the Gemini API. " +
                "Don't run tasks on screens showing things you don't want sent.",
            fontSize = 12.sp,
        )
    }
}
