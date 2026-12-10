package dev.phoneagent

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val purple = 0xFFA855F7
            val scheme = if (isSystemInDarkTheme())
                darkColorScheme(primary = androidx.compose.ui.graphics.Color(purple))
            else lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF7E22CE))
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { App() } }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TabRow(selectedTabIndex = tab) {
            listOf("Nexie", "Stats", "Settings").forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        when (tab) {
            0 -> HomeTab(goSettings = { tab = 2 })
            1 -> StatsTab()
            else -> SettingsTab()
        }
    }
}

@Composable
fun HomeTab(goSettings: () -> Unit) {
    val ctx = LocalContext.current
    val svcUp by AgentState.serviceUp.collectAsState()
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var hasKey by remember { mutableStateOf(Prefs.apiKey(ctx).isNotBlank()) }
    LaunchedEffect(Unit) {
        while (true) {
            overlayOk = Settings.canDrawOverlays(ctx)
            hasKey = Prefs.apiKey(ctx).isNotBlank()
            delay(1000)
        }
    }
    val ready = svcUp && overlayOk && hasKey

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painterResource(R.drawable.nexie_logo), contentDescription = "Nexie logo",
            modifier = Modifier.size(120.dp).clip(RoundedCornerShape(28.dp)),
        )
        Text("Nexie", style = MaterialTheme.typography.headlineMedium)
        Text("Tell your phone what to do.", style = MaterialTheme.typography.bodyMedium)

        Step(hasKey, "Add your Gemini API key", "Paste it in Settings.", "Settings", goSettings)
        Step(overlayOk, "Allow display over other apps", "Lets Nexie float on top of any app.", "Allow") {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        Step(svcUp, "Turn on Nexie in Accessibility",
            "Lets Nexie see and tap the screen. If it's greyed out: App info > ⋮ > Allow restricted settings.", "Open") {
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        Button(
            onClick = { AgentService.instance?.showNexie(); (ctx as? Activity)?.moveTaskToBack(true) },
            enabled = ready, modifier = Modifier.fillMaxWidth(),
        ) { Text(if (ready) "Launch Nexie" else "Finish the steps above") }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("How to use Nexie", style = MaterialTheme.typography.titleMedium)
                Text(
                    "• Tap the floating moon bubble to open Nexie's panel on top of any app.\n" +
                        "• Type what you want and send. Several things at once is fine, e.g. \"turn on Wi-Fi, lower the volume and open Spotify\".\n" +
                        "• Nexie works on the screen you're looking at. While it works you'll see a small pill with a ■ Stop button.\n" +
                        "• Nexie asks before sending, buying or deleting anything.\n" +
                        "• Drag the panel by its name, tap – to shrink it, ✕ to hide it (reopen it here with Launch Nexie).\n" +
                        "• Live battery, RAM, temperature and network stats sit at the top of the panel.",
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
fun Step(done: Boolean, title: String, desc: String, action: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (done) "✅" else "⬜", fontSize = 20.sp)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(desc, style = MaterialTheme.typography.bodySmall)
            }
            if (!done) Button(onClick = onClick) { Text(action) }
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
            label = { Text("Model") }, singleLine = true,
            supportingText = { Text("Default: $DEFAULT_MODEL (needs function calling + image input)") },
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
