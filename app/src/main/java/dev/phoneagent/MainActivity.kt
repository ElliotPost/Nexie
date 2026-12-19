package dev.phoneagent

import android.app.Activity
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFFA855F7))
            else lightColorScheme(primary = Color(0xFF7E22CE))
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { App() } }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    val titles = listOf("Nexie", "Permissions", "Schedule", "Shortcuts", "History", "Stats", "Settings")
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> HomeTab(goPerms = { tab = 1 }, goSettings = { tab = 6 })
            1 -> PermissionsTab()
            2 -> ScheduleTab()
            3 -> ShortcutsTab()
            4 -> HistoryTab()
            5 -> StatsTab()
            else -> SettingsTab()
        }
    }
}

private fun toast(c: android.content.Context, msg: String) = Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()

// ───────────────────────── Home ─────────────────────────

@Composable
fun HomeTab(goPerms: () -> Unit, goSettings: () -> Unit) {
    val ctx = LocalContext.current
    val svcUp by AgentState.serviceUp.collectAsState()
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var hasKey by remember { mutableStateOf(Prefs.apiKey(ctx).isNotBlank()) }
    var perms by remember { mutableStateOf(Perms.read(ctx)) }
    LaunchedEffect(Unit) {
        while (true) {
            overlayOk = Settings.canDrawOverlays(ctx)
            hasKey = Prefs.apiKey(ctx).isNotBlank()
            perms = Perms.read(ctx)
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
        Text("A little stick figure who lives on your screen and does things for you.", style = MaterialTheme.typography.bodyMedium)

        Step(hasKey, "Add your Gemini API key", "Paste it in Settings.", "Settings", goSettings)
        Step(overlayOk, "Allow display over other apps", "Lets Nexie float on top of any app.", "Allow") { Perms.openOverlay(ctx) }
        Step(svcUp, "Turn on Nexie in Accessibility",
            "Lets Nexie see and tap the screen. If it's greyed out: App info > ⋮ > Allow restricted settings.", "Open") { Perms.openAccessibility(ctx) }
        Step(perms.grantedCount == perms.total, "Optional permissions: ${perms.grantedCount} of ${perms.total} granted",
            "Voice, notifications, scheduling, brightness and Do Not Disturb need these.", "Review", goPerms)

        Button(
            onClick = { AgentService.instance?.showNexie(); (ctx as? Activity)?.moveTaskToBack(true) },
            enabled = ready, modifier = Modifier.fillMaxWidth(),
        ) { Text(if (ready) "Launch Nexie" else "Finish the first three steps") }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("How to use Nexie", style = MaterialTheme.typography.titleMedium)
                Text(
                    "• Nexie is a little orange stick figure. He walks around your screen, plays, and checks the time on his Minecraft clock.\n" +
                        "• Tap him to open a mini box and type, or tap 🎤 and talk. Drag him to pick him up.\n" +
                        "• He acts out your tasks, and brings a ladder when a button is too high to reach.\n" +
                        "• Several things at once is fine: \"turn on Do Not Disturb, set brightness to 20% and open Spotify\".\n" +
                        "• Nexie searches the internet itself for facts, news and how-tos.\n" +
                        "• It can read your notifications and reply (you approve every reply).\n" +
                        "• Schedule tasks, save ⚡ shortcuts, and review everything in History. ☰ in the mini box opens the full panel.\n" +
                        "• A small pill with ■ Stop shows while Nexie works. Nexie asks before sending, buying or deleting.",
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

// ───────────────────────── Permissions ─────────────────────────

@Composable
fun PermissionsTab() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val p = remember(tick) { Perms.read(ctx) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Permissions", style = MaterialTheme.typography.titleLarge)
        Text("Nexie works without these, but each one unlocks something. On Android 13+ you may first need App info > ⋮ > Allow restricted settings.",
            style = MaterialTheme.typography.bodySmall)

        Step(p.runtime, "Microphone, contacts & notifications",
            "Voice mode, looking up contacts, and alerts for scheduled tasks. If nothing happens, open App info and allow them there.",
            "Allow") { launcher.launch(Perms.runtimePermissions()) }
        Step(p.notifAccess, "Notification access",
            "Lets Nexie read, dismiss and reply to notifications.", "Open") { Perms.openNotifAccess(ctx) }
        Step(p.battery, "Run in the background",
            "Stops Android from putting Nexie to sleep, so schedules and the floating bubble keep working.", "Allow") { Perms.openBattery(ctx) }
        if (Perms.isHuawei) Step(false, "Huawei: auto-start & background",
            "On Huawei/Honor, also open App launch for Nexie and choose Manage manually: allow auto-launch, secondary launch and run in background.",
            "Open") { Perms.openHuaweiKeepAlive(ctx) }
        Step(p.exactAlarm, "Exact alarms",
            "Lets scheduled tasks start at the exact minute.", "Allow") { Perms.openExactAlarm(ctx) }
        Step(p.writeSettings, "Modify system settings",
            "Lets Nexie change screen brightness directly.", "Allow") { Perms.openWriteSettings(ctx) }
        Step(p.dnd, "Do Not Disturb access",
            "Lets Nexie switch Do Not Disturb and silent mode.", "Allow") { Perms.openDnd(ctx) }
        OutlinedButton(onClick = { Perms.openAppInfo(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Open Nexie's App info") }
    }
}

// ───────────────────────── Schedule ─────────────────────────

@Composable
fun ScheduleTab() {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(Store.schedules(ctx)) }
    var task by remember { mutableStateOf("") }
    var hour by remember { mutableStateOf("8") }
    var minute by remember { mutableStateOf("00") }
    var days by remember { mutableIntStateOf(31) }
    val dayNames = listOf("M", "T", "W", "T", "F", "S", "S")

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Scheduled tasks", style = MaterialTheme.typography.titleLarge)
        Text("Nexie runs these by itself. The phone must be on and Nexie's accessibility service enabled. " +
            "If the phone is locked, Nexie waits and runs the task when you unlock. Scheduled runs never send, buy or delete anything, " +
            "because nobody is there to approve.", style = MaterialTheme.typography.bodySmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(task, { task = it }, Modifier.fillMaxWidth(), label = { Text("What should Nexie do?") })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(hour, { hour = it.take(2) }, Modifier.width(80.dp), label = { Text("Hour") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text(":")
                    OutlinedTextField(minute, { minute = it.take(2) }, Modifier.width(80.dp), label = { Text("Min") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text(Scheduler.daysLabel(days), style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    dayNames.forEachIndexed { i, n ->
                        val on = (days and (1 shl i)) != 0
                        if (on) Button(onClick = { days = days xor (1 shl i) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(n) }
                        else OutlinedButton(onClick = { days = days xor (1 shl i) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(n) }
                    }
                }
                Button(onClick = {
                    val h = hour.toIntOrNull(); val m = minute.toIntOrNull()
                    if (task.isBlank() || h == null || m == null || h !in 0..23 || m !in 0..59) toast(ctx, "Enter a task and a valid time")
                    else {
                        Store.addSchedule(ctx, task.trim(), h, m, days)
                        items = Store.schedules(ctx); task = ""
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Add schedule") }
            }
        }

        items.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("%02d:%02d · %s".format(s.hour, s.minute, Scheduler.daysLabel(s.days)), style = MaterialTheme.typography.titleSmall)
                        Text(s.task, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = s.enabled, onCheckedChange = { on ->
                        val updated = s.copy(enabled = on)
                        Store.saveSchedules(ctx, Store.schedules(ctx).map { if (it.id == s.id) updated else it })
                        if (on) Scheduler.schedule(ctx, updated) else Scheduler.cancel(ctx, s.id)
                        items = Store.schedules(ctx)
                    })
                    TextButton(onClick = {
                        Scheduler.cancel(ctx, s.id)
                        Store.saveSchedules(ctx, Store.schedules(ctx).filter { it.id != s.id })
                        items = Store.schedules(ctx)
                    }) { Text("Delete") }
                }
            }
        }
        if (items.isEmpty()) Text("No schedules yet. You can also tell Nexie: \"every weekday at 8 open my calendar\".", style = MaterialTheme.typography.bodySmall)
    }
}

// ───────────────────────── Shortcuts ─────────────────────────

@Composable
fun ShortcutsTab() {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(Store.shortcuts(ctx)) }
    var name by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Shortcuts", style = MaterialTheme.typography.titleLarge)
        Text("Saved tasks appear as ⚡ buttons in Nexie's panel. One tap runs them.", style = MaterialTheme.typography.bodySmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("Name (e.g. Bedtime)") }, singleLine = true)
                OutlinedTextField(task, { task = it }, Modifier.fillMaxWidth(), label = { Text("What should Nexie do?") })
                Button(onClick = {
                    if (name.isBlank() || task.isBlank()) toast(ctx, "Enter a name and a task")
                    else {
                        Store.saveShortcuts(ctx, Store.shortcuts(ctx) + Shortcut(name.trim(), task.trim()))
                        items = Store.shortcuts(ctx); name = ""; task = ""
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Save shortcut") }
            }
        }
        items.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("⚡ ${s.name}", style = MaterialTheme.typography.titleSmall)
                        Text(s.task, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        val svc = AgentService.instance
                        if (svc == null) toast(ctx, "Turn on Nexie in Accessibility first") else svc.startTask(s.task)
                    }) { Text("Run") }
                    TextButton(onClick = {
                        Store.saveShortcuts(ctx, Store.shortcuts(ctx).filter { it != s })
                        items = Store.shortcuts(ctx)
                    }) { Text("Delete") }
                }
            }
        }
    }
}

// ───────────────────────── History ─────────────────────────

@Composable
fun HistoryTab() {
    val ctx = LocalContext.current
    var runs by remember { mutableStateOf(Store.runs(ctx)) }
    var open by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { while (true) { runs = Store.runs(ctx); delay(2000) } }
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (runs.isNotEmpty()) TextButton(onClick = { Store.saveRuns(ctx, emptyList()); runs = emptyList() }) { Text("Clear all") }
        }
        Text("Every task Nexie ran, with each action and result. \"Run again\" sends the same request fresh.", style = MaterialTheme.typography.bodySmall)
        if (runs.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
        runs.forEach { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (r.ok) "✅" else "❌")
                        Column(Modifier.weight(1f).clickable { open = if (open == r.ts) null else r.ts }) {
                            Text(r.task, style = MaterialTheme.typography.titleSmall)
                            Text(fmt.format(Date(r.ts)) + " · " + r.summary.take(120), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (open == r.ts) {
                        Text(r.log.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                val svc = AgentService.instance
                                if (svc == null) toast(ctx, "Turn on Nexie in Accessibility first") else svc.startTask(r.task)
                            }) { Text("Run again") }
                            TextButton(onClick = {
                                Store.saveShortcuts(ctx, Store.shortcuts(ctx) + Shortcut(r.task.take(20), r.task))
                                toast(ctx, "Saved as a shortcut")
                            }) { Text("Save as shortcut") }
                            TextButton(onClick = {
                                Store.saveRuns(ctx, Store.runs(ctx).filter { it.ts != r.ts }); runs = Store.runs(ctx)
                            }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}

// ───────────────────────── Stats ─────────────────────────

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

// ───────────────────────── Settings ─────────────────────────

@Composable
fun SettingsTab() {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf(Prefs.apiKey(ctx)) }
    var model by remember { mutableStateOf(Prefs.model(ctx)) }
    var shots by remember { mutableStateOf(Prefs.screenshots(ctx)) }
    var confirm by remember { mutableStateOf(Prefs.confirmAll(ctx)) }
    var speak by remember { mutableStateOf(Prefs.speakAll(ctx)) }
    var anim by remember { mutableIntStateOf(Prefs.animSpeed(ctx)) }
    var roam by remember { mutableStateOf(Prefs.roam(ctx)) }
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
            supportingText = { Text("Default: $DEFAULT_MODEL. Needs function calling, image + audio input, and Google Search grounding.") },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = shots, onCheckedChange = { shots = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Send screenshots to Gemini")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = confirm, onCheckedChange = { confirm = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Ask me before every action")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = speak, onCheckedChange = { speak = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Speak answers out loud (even for typed tasks)")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = roam, onCheckedChange = { roam = it; saved = false })
            Spacer(Modifier.width(12.dp)); Text("Let Nexie walk around and play when idle")
        }
        Text("Task animations (how Nexie acts out what he's doing)", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Off", "Normal", "Fast").forEachIndexed { i, label ->
                if (anim == i) Button(onClick = { anim = i; saved = false }) { Text(label) }
                else OutlinedButton(onClick = { anim = i; saved = false }) { Text(label) }
            }
        }
        Button(onClick = { Prefs.save(ctx, key, model, shots, confirm, speak, anim, roam); saved = true }) {
            Text(if (saved) "Saved ✓" else "Save")
        }
        Text(
            "Privacy: while a task runs, the text on your screen (and a screenshot, if enabled) is sent to the Gemini API. " +
                "So are voice recordings (to turn them into text), web-search questions, notification text and contact lookups when Nexie uses them. " +
                "Don't run tasks on screens showing things you don't want sent.\n\n" +
                "Nexie's idle reactions (looking where you tapped, hopping when you switch apps) happen on the phone only. " +
                "He sees where a tap or scroll happened, never what's on screen, and nothing is stored or sent.",
            fontSize = 12.sp,
        )
    }
}
