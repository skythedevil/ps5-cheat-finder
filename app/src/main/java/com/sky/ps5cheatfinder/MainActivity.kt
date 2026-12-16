package com.sky.ps5cheatfinder

import android.os.Bundle
import android.content.Intent
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DashboardServer.start()
        setContent {
            val colors = lightColorScheme(
                primary = androidx.compose.ui.graphics.Color(0xFF167D45),
                onPrimary = androidx.compose.ui.graphics.Color.White,
                secondary = androidx.compose.ui.graphics.Color(0xFFC62828),
                onSecondary = androidx.compose.ui.graphics.Color.White,
                error = androidx.compose.ui.graphics.Color(0xFFB71C1C),
                onError = androidx.compose.ui.graphics.Color.White,
                background = androidx.compose.ui.graphics.Color.White,
                onBackground = androidx.compose.ui.graphics.Color(0xFF111111),
                surface = androidx.compose.ui.graphics.Color.White,
                onSurface = androidx.compose.ui.graphics.Color(0xFF111111),
                surfaceVariant = androidx.compose.ui.graphics.Color(0xFFF1F3F1),
                onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFF252525),
                outline = androidx.compose.ui.graphics.Color(0xFF555555)
            )
            MaterialTheme(colorScheme = colors) { AppScreen() }
        }
    }
}

private const val GAME_PROCESS = "eboot.bin"
private const val CHEAT_FILE_NAME = "cheats.json"

@Composable
fun AppScreen() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var ip by remember { mutableStateOf("192.168.1.") }
    var updateInfo by remember { mutableStateOf("Checking latest release…") }
    var updateUrl by remember { mutableStateOf("https://github.com/skythedevil/ps5-cheat-finder/releases/latest") }
    var checkingUpdate by remember { mutableStateOf(false) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var scanElapsedSeconds by remember { mutableIntStateOf(0) }
    var nextProgress by remember { mutableIntStateOf(0) }
    var nextTotal by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Not connected") }
    var gameMessage by remember { mutableStateOf("Connect to your PS5, launch the game, then tap Find game.") }
    var gameInfo by remember { mutableStateOf("Game metadata not loaded yet.") }
    var findingGame by remember { mutableStateOf(false) }
    var conn by remember { mutableStateOf<Ps5Connection?>(null) }
    var pid by remember { mutableStateOf<Int?>(null) }
    var scanner by remember { mutableStateOf<MemoryScanner?>(null) }
    var typeIndex by remember { mutableIntStateOf(4) }
    var modeIndex by remember { mutableIntStateOf(0) }
    var searchText by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }
    var count by remember { mutableIntStateOf(0) }
    var resultVersion by remember { mutableIntStateOf(0) }
    var scanMessage by remember { mutableStateOf("Enter a value visible in-game, then run First scan.") }
    var aobPattern by remember { mutableStateOf("48 8B ?? ??") }
    var aobRadius by remember { mutableStateOf("128") }
    var aobResults by remember { mutableStateOf<List<Long>>(emptyList()) }
    var logText by remember { mutableStateOf("") }
    var lastErrorReport by remember { mutableStateOf("") }
    val table = remember { mutableStateListOf<CheatEntry>() }
    val gameFileKey = remember(gameInfo) { Regex("Title ID: ([^ ·]+)").find(gameInfo)?.groupValues?.get(1)?.replace(Regex("[^A-Za-z0-9_-]"), "")?.takeIf { it.isNotBlank() } ?: "eboot-bin" }
    val gameCheatFile = remember(gameFileKey) { File(File(context.filesDir, "cheats").apply { mkdirs() }, "$gameFileKey.json") }
    val types = ValueType.entries
    val modes = CompareMode.entries
    val type = types[typeIndex]
    val mode = modes[modeIndex]

    // AI settings live only in Compose memory; they are not written to files.
    val aiTypes = AiProviderType.entries
    var aiIndex by remember { mutableIntStateOf(AiProviderType.OPENROUTER.ordinal) }
    var aiKey by remember { mutableStateOf("") }
    var aiModel by remember { mutableStateOf(AiProviderType.OPENROUTER.defaultModel) }
    var aiBaseUrl by remember { mutableStateOf("https://openrouter.ai/api/v1") }
    var aiTesting by remember { mutableStateOf(false) }
    var aiQuestion by remember { mutableStateOf("") }
    val aiType = aiTypes[aiIndex]

    fun captureError(stage: String, error: Throwable) {
        val report = ErrorReporter.build(stage, error, ip, pid, type.label, mode.label, "1.12", logText)
        lastErrorReport = report
        val code = report.lineSequence().firstOrNull { it.startsWith("Error code:") } ?: "Error code: PS5CF-UNKNOWN"
        logText += "$code\n$stage failed: ${error.message ?: error.javaClass.simpleName}\n"
    }

    LaunchedEffect(isScanning) {
        if (isScanning) {
            scanElapsedSeconds = 0
            while (isScanning) { delay(1000); scanElapsedSeconds++ }
        }
    }

    LaunchedEffect(Unit) {
        checkingUpdate = true
        try {
            val info = withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url("https://api.github.com/repos/skythedevil/ps5-cheat-finder/releases/latest")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                OkHttpClient().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("GitHub returned HTTP ${response.code}")
                    val json = JSONObject(response.body?.string().orEmpty())
                    val tag = json.optString("tag_name", "Latest release")
                    val title = json.optString("name", tag).ifBlank { tag }
                    val body = json.optString("body", "").trim().take(500)
                    val html = json.optString("html_url", "https://github.com/skythedevil/ps5-cheat-finder/releases/latest")
                    val apk = json.optJSONArray("assets")?.let { assets ->
                        (0 until assets.length()).map { assets.getJSONObject(it) }
                            .firstOrNull { it.optString("name").endsWith(".apk", true) }
                            ?.optString("browser_download_url")
                    }
                    Pair("$title ($tag)" + if (body.isNotBlank()) "\\n$body" else "", apk ?: html)
                }
            }
            updateInfo = "Latest release: ${info.first}"
            updateUrl = info.second
        } catch (e: Exception) {
            updateInfo = "Could not check updates: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            checkingUpdate = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val action = DashboardData.pollAction()
            if (action != null) {
                when (action.action) {
                    "find" -> scope.launch {
                        val c = conn
                        if (c == null) {
                            gameMessage = "Not connected. Connect to PS5 in the Android app first."
                            status = "Not connected"
                        } else {
                            findingGame = true
                            try {
                                val processes = withContext(Dispatchers.IO) { c.listProcesses() }
                                val found = processes.firstOrNull { it.first.equals(GAME_PROCESS, ignoreCase = true) }?.second
                                if (found != null) {
                                    pid = found; scanner = null; count = 0
                                    gameMessage = "Game found: $GAME_PROCESS (PID $found)."
                                    gameInfo = try { withContext(Dispatchers.IO) { c.processInfo(found) }.let { "Name: ${it.name} · Path: ${it.path} · Title ID: ${it.titleId} · Content ID: ${it.contentId}" } } catch (e: Exception) { "PID $found found. Metadata unavailable: ${e.message ?: e.javaClass.simpleName}" }
                                    status = "Connected · game found"
                                } else {
                                    gameMessage = "$GAME_PROCESS not found. Launch GTA V and try again."
                                }
                            } catch (e: Exception) {
                                gameMessage = "Find game failed: ${e.message ?: e.javaClass.simpleName}"
                            } finally { findingGame = false }
                        }
                    }
                    "type" -> action.value.toIntOrNull()?.let { typeIndex = it.coerceIn(0, types.lastIndex) }
                    "mode" -> action.value.toIntOrNull()?.let { modeIndex = it.coerceIn(0, modes.lastIndex) }
                    "first" -> {
                        searchText = action.value
                        scope.launch {
                            val c = conn; val p = pid
                            if (c == null || p == null) {
                                scanMessage = "Connect and find the game in the Android app first."
                            } else {
                                val selectedType = types[typeIndex]
                                val s = MemoryScanner(c, p, selectedType)
                                isScanning = true
                                scanMessage = "First scan running… keep this app open. PS5Debug returns results when the scan finishes."
                                try {
                                    val n = withContext(Dispatchers.IO) { s.firstScan(action.value) }
                                    if (n < 0) scanMessage = "Invalid number for ${selectedType.label}. Enter a valid value and retry."
                                    else { scanner = s; count = n; scanMessage = "First scan complete: $n candidates." }
                                } catch (e: Exception) {
                                    scanMessage = "First scan failed: ${e.message ?: e.javaClass.simpleName}. Reconnect to PS5 before retrying."
                                } finally { isScanning = false }
                            }
                        }
                    }
                    "next" -> {
                        searchText = action.value
                        scope.launch {
                            val s = scanner
                            if (s == null) scanMessage = "Run First scan before Next scan."
                            else try {
                                val n = withContext(Dispatchers.IO) { s.nextScan(modes[modeIndex], action.value) }
                                if (n < 0) scanMessage = "Enter a valid comparison value."
                                else { count = n; scanMessage = "Next scan complete: $n candidates." }
                            } catch (e: Exception) {
                                scanMessage = "Next scan failed: ${e.message ?: e.javaClass.simpleName}"
                            }
                        }
                    }
                }
            }
            delay(150)
        }
    }

    LaunchedEffect(conn, pid) {
        while (true) {
            val c = conn
            val p = pid
            if (c != null && p != null && table.any { it.lockedValue != null }) {
                withContext(Dispatchers.IO) { Freezer.applyLocks(c, p, table.toList()) }
            }
            delay(300)
        }
    }

    LaunchedEffect(conn, pid, scanner, typeIndex, status, gameMessage, count) {
        while (true) {
            val c = conn
            val p = pid
            val s = scanner
            if (c != null && p != null && s != null && s.candidates.size in 1..9) {
                try {
                    withContext(Dispatchers.IO) { s.refreshCurrentValues() }
                    resultVersion++
                } catch (_: Exception) { }
            }
            val rows = s?.candidates?.takeIf { it.size < 10 }?.map {
                DashboardRow(it.address, s.type.toText(it.lastBytes), s.type.toText(it.currentBytes))
            } ?: emptyList()
            DashboardData.update(
                if (p != null) "Game found · PID $p" else if (conn != null) status else "Not connected",
                p, type.label, count, rows, if (scanMessage.startsWith("First scan failed") || scanMessage.startsWith("Next scan failed")) scanMessage else if (scanMessage != "Enter a value visible in-game, then run First scan.") scanMessage else gameMessage, gameInfo
            )
            delay(700)
        }
    }

    Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White).padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("PS5 CHEAT FINDER", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Text("Installed version: 1.12", style = MaterialTheme.typography.bodySmall)
        Text(updateInfo, style = MaterialTheme.typography.bodyMedium)
        Button(
            enabled = !checkingUpdate && !downloadingUpdate,
            onClick = {
                if (updateUrl.substringBefore("?").endsWith(".apk", ignoreCase = true)) {
                    scope.launch {
                        downloadingUpdate = true
                        updateInfo = "Downloading update inside the app…"
                        try {
                            val apkFile = withContext(Dispatchers.IO) { downloadUpdateApk(context, updateUrl) }
                            val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                            val installIntent = Intent(Intent.ACTION_VIEW)
                                .setDataAndType(apkUri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(installIntent)
                            updateInfo = "Update downloaded. Confirm Install/Update in Android’s installer."
                        } catch (e: Exception) {
                            updateInfo = "Update failed: ${e.message ?: e.javaClass.simpleName}"
                        } finally { downloadingUpdate = false }
                    }
                } else {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateUrl))) }
                    catch (e: Exception) { updateInfo = "Could not open releases: ${e.message ?: e.javaClass.simpleName}" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(when { checkingUpdate -> "Checking latest build…"; downloadingUpdate -> "Downloading update…"; updateUrl.substringBefore("?").endsWith(".apk", true) -> "Install latest update"; else -> "Open latest release" }) }
        Text("The app downloads the update itself and opens Android’s installer. Android still requires confirmation.", style = MaterialTheme.typography.bodySmall)
        Text("Status: $status")
        Text("Laptop dashboard: http://" + DashboardServer.localIp(context) + ":" + DashboardServer.PORT, color = MaterialTheme.colorScheme.primary)
        Text("Keep phone and laptop on the same Wi-Fi. Dashboard controls are available in your browser.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Text("1. Connect", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(ip, { ip = it }, label = { Text("PS5 IP address") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            scope.launch {
                val c = Ps5Connection(ip)
                val ok = withContext(Dispatchers.IO) { c.connect() }
                if (ok) { conn = c; status = "Connected" } else status = "Could not connect (is ps5debug-NG running?)"
            }
        }) { Text("Connect") }
        Button(
            enabled = !findingGame,
            onClick = {
                val c = conn
                if (c == null) {
                    gameMessage = "Not connected. Enter the PS5 IP and tap Connect first."
                    logText += "Find game: connect to the PS5 first.\\n"
                    return@Button
                }
                findingGame = true
                gameMessage = "Checking the PS5 process list…"
                scope.launch {
                    try {
                        val processes = withContext(Dispatchers.IO) { c.listProcesses() }
                        val found = processes.firstOrNull { it.first.equals(GAME_PROCESS, ignoreCase = true) }?.second
                        if (found != null) {
                            pid = found
                            scanner = null
                            count = 0
                            gameMessage = "Game found: $GAME_PROCESS (PID $found). You can run First scan."
                            gameInfo = try { withContext(Dispatchers.IO) { c.processInfo(found) }.let { "Name: ${it.name} · Path: ${it.path} · Title ID: ${it.titleId} · Content ID: ${it.contentId}" } } catch (e: Exception) { "PID $found found. Metadata unavailable: ${e.message ?: e.javaClass.simpleName}" }
                            logText += "Found $GAME_PROCESS, PID $found.\\n"
                        } else {
                            gameMessage = "No $GAME_PROCESS found. Launch the game on PS5, then tap Find game again."
                            logText += "$GAME_PROCESS not found in ${processes.size} listed processes. Make sure the game is running and PS5Debug-NG is attached. Processes reported by PS5Debug:\\n"
                            logText += if (processes.isEmpty()) "PS5Debug returned no processes.\\n" else processes.take(40).joinToString("\\n") { "${it.first.ifBlank { "(unnamed)" }} (PID ${it.second})" } + "\\n"
                        }
                    } catch (e: Exception) {
                        val error = e.message ?: e.javaClass.simpleName
                        gameMessage = "Find game failed: $error"
                        logText += "Find game failed: $error\\n"
                    } finally {
                        findingGame = false
                    }
                }
            }
        ) { Text(if (findingGame) "Searching…" else "Find game") }
        Text(gameMessage, color = if (gameMessage.startsWith("Game found")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)

        Spacer(Modifier.height(12.dp))
        Text("2. Search", style = MaterialTheme.typography.titleMedium)
        Button(onClick = { typeIndex = (typeIndex + 1) % types.size }) { Text("Value type: ${type.label} (tap to change)") }
        Button(onClick = { modeIndex = (modeIndex + 1) % modes.size }) { Text("Next-scan compare: ${mode.label} (tap to change)") }
        OutlinedTextField(searchText, { searchText = it }, label = { Text("Value you see in game") }, modifier = Modifier.fillMaxWidth())
        Button(enabled = !isScanning, onClick = {
            val c = conn; val p = pid
            if (c == null || p == null) { logText += "Connect and find the game first.\n"; return@Button }
            isScanning = true
            scanMessage = "First scan running… keep this app open."
            scope.launch {
                val s = MemoryScanner(c, p, type)
                try {
                    val n = withContext(Dispatchers.IO) { s.firstScan(searchText) }
                    if (n < 0) {
                        logText += "Enter a valid number for the selected value type (${type.label}).\n"
                        scanMessage = "Enter a valid number for ${type.label}."
                        return@launch
                    }
                    scanner = s
                    count = n
                    logText += "First scan (${type.label}, exact value $searchText): $n results\n"
                    scanMessage = if (n == 0) "0 matches: PID $p is valid, but the exact value/type may not match. Try Float for decimal game values, then change the in-game value and scan again." else "Found $n candidates. Current values refresh automatically when fewer than 10 remain."
                    if (n == 0) logText += "No exact matches. Try the Float type for decimal values, check the displayed value carefully, and scan again after changing it in-game. PID $p was found, but that does not guarantee the selected type/value exists in memory.\n"
                } catch (e: Exception) {
                    captureError("First scan", e)
                    scanMessage = "First scan failed: ${e.message ?: e.javaClass.simpleName}. Tap Copy error report below."
                } finally {
                    isScanning = false
                }
            }
        }) { Text(if (isScanning) "Scanning… ${scanElapsedSeconds}s" else "First scan (exact value)") }
        if (isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("Scan in progress: ${scanElapsedSeconds}s elapsed. Keep the app open.", style = MaterialTheme.typography.bodySmall)
        }
        Text(scanMessage, color = if (scanMessage.startsWith("0 matches") || scanMessage.startsWith("First scan failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        Button(enabled = !isScanning, onClick = {
            val s = scanner
            if (s == null) { logText += "Do a first scan first.\\n"; return@Button }
            val entered = searchText.trim()
            if (entered.isEmpty()) { scanMessage = "Enter a comparison value."; return@Button }
            nextProgress = 0
            nextTotal = s.candidates.size
            isScanning = true
            scanMessage = "Checking existing candidates against $entered using ${mode.label}…"
            scope.launch {
                try {
                    val n = withContext(Dispatchers.IO) {
                        s.nextScan(mode, entered) { done, total -> nextProgress = done; nextTotal = total }
                    }
                    if (n < 0) scanMessage = "Invalid comparison value for ${s.type.label}."
                    else {
                        count = n
                        scanMessage = "Next scan complete. Checked $nextTotal addresses against $entered; $n remain."
                        logText += "Next scan ${mode.label}: value=$entered, checked=$nextTotal, remaining=$n\\n"
                    }
                } catch (e: Exception) {
                    captureError("Next scan", e)
                    scanMessage = "Next scan failed: ${e.message ?: e.javaClass.simpleName}. Copy the error report."
                } finally { isScanning = false }
            }
        }) { Text(if (isScanning && nextTotal > 0) "Next scan $nextProgress/$nextTotal" else "Next scan") }
        if (isScanning && nextTotal > 0) {
            LinearProgressIndicator(progress = { nextProgress.toFloat() / nextTotal.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text("Checked $nextProgress of $nextTotal addresses against the value in the field.", style = MaterialTheme.typography.bodySmall)
        }
        if (lastErrorReport.isNotBlank()) {
            Button(onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("PS5 Cheat Finder error report", lastErrorReport))
                logText += "Error report copied to clipboard.\\n"
            }) { Text("Copy error report") }
        }

        Spacer(Modifier.height(12.dp))
        Text("3. Results: $count" + if (count in 1..9) " · live refresh #$resultVersion" else "", style = MaterialTheme.typography.titleMedium)
        if (count in 1..9) Text("Live values update automatically. ‘scan’ is the comparison baseline; ‘now’ is the latest read.", style = MaterialTheme.typography.bodySmall)
        scanner?.candidates?.take(20)?.forEach { cand ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("0x" + cand.address.toString(16) + "\nscan: " + type.toText(cand.lastBytes) + "  now: " + type.toText(cand.currentBytes), modifier = Modifier.weight(1f))
                Button(onClick = { table.add(CheatEntry("Found " + cand.address.toString(16), cand.address, type)) }) { Text("Add") }
            }
        }
        if (count > 20) Text("Showing first 20 of $count")

        Spacer(Modifier.height(12.dp))
        Text("4. AOB signature search (near scan results)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary)
        Text("Searches for a byte pattern in a small memory window around your existing value-scan results. This is not a whole-process scan. Use ?? for wildcard bytes.")
        OutlinedTextField(aobPattern, { aobPattern = it }, label = { Text("Pattern (e.g. 48 8B ?? 01)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(aobRadius, { aobRadius = it }, label = { Text("Radius around each candidate (1–512 bytes)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            val c = conn; val p = pid; val s = scanner
            val radius = aobRadius.toIntOrNull()
            if (c == null || p == null || s == null) { logText += "Connect, find the game, and run a value scan first.\\n"; return@Button }
            if (radius == null || radius !in 1..512) { logText += "Radius must be between 1 and 512 bytes.\\n"; return@Button }
            scope.launch {
                try {
                    val seeds = s.candidates.map { it.address }
                    val results = withContext(Dispatchers.IO) { AobScanner.scanNearCandidates(c, p, seeds, aobPattern, radius) }
                    aobResults = results
                    logText += "AOB search found ${results.size} matches near up to 300 anchors.\\n"
                } catch (e: Exception) {
                    logText += "AOB search failed: ${e.message ?: "unknown error"}\\n"
                }
            }
        }) { Text("Search pattern near candidates") }
        if (aobResults.isNotEmpty()) {
            Text("AOB matches: ${aobResults.size}", style = MaterialTheme.typography.titleSmall)
            aobResults.take(20).forEach { address ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("0x" + address.toString(16), modifier = Modifier.weight(1f))
                    Button(onClick = {
                        if (table.none { it.address == address }) table.add(CheatEntry("AOB " + address.toString(16), address, type))
                        else logText += "That address is already in the cheat table.\\n"
                    }) { Text("Add") }
                }
            }
            if (aobResults.size > 20) Text("Showing first 20 of ${aobResults.size} matches.")
        }

        Spacer(Modifier.height(12.dp))
        Text("5. Change value", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(newValue, { newValue = it }, label = { Text("New value (used by Freeze and Write)") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            val c = conn; val p = pid; val s = scanner
            if (c == null || p == null || s == null) { logText += "Do a scan first.\n"; return@Button }
            scope.launch {
                val n = withContext(Dispatchers.IO) { s.writeToAll(newValue) }
                if (n < 0) logText += "Type a valid new value first.\n" else logText += "Wrote $newValue to $n addresses\n"
            }
        }) { Text("Write new value to all results") }

        Spacer(Modifier.height(12.dp))
        Text("5. Cheat table", style = MaterialTheme.typography.titleMedium)
        if (table.isEmpty()) Text("Empty. Add addresses from the results above.")
        table.forEachIndexed { index, entry ->
            var editLabel by remember(entry.address, entry.label) { mutableStateOf(entry.label) }
            var editType by remember(entry.address, entry.type) { mutableStateOf(entry.type) }
            var editValue by remember(entry.address, entry.type) { mutableStateOf(entry.value ?: entry.lockedValue ?: "") }
            var typeMenu by remember(entry.address) { mutableStateOf(false) }
            Column(Modifier.padding(vertical = 8.dp)) {
                Text("0x${entry.address.toString(16)}", style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(value = editLabel, onValueChange = { editLabel = it }, label = { Text("Entry name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Box {
                    OutlinedButton(onClick = { typeMenu = true }) { Text("Data type: ${editType.label}") }
                    DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                        types.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                editType = option
                                editValue = entry.value ?: entry.lockedValue ?: ""
                                typeMenu = false
                            })
                        }
                    }
                }
                OutlinedTextField(value = editValue, onValueChange = { editValue = it }, label = { Text("Value") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(if (entry.lockedValue == null) "Not frozen" else "Frozen at ${entry.lockedValue}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        if (table.getOrNull(index)?.address == entry.address)
                            table[index] = entry.copy(label = editLabel.trim().ifBlank { entry.label }, type = editType)
                    }) { Text("Save entry") }
                    OutlinedButton(onClick = {
                        val c = conn; val p = pid
                        if (c == null || p == null) logText += "Connect to the game before refreshing.\\n"
                        else scope.launch {
                            try {
                                val bytes = withContext(Dispatchers.IO) { c.readMemory(p, entry.address, editType.size) }
                                if (bytes == null) logText += "Could not read 0x${entry.address.toString(16)}\\n"
                                else {
                                    editValue = editType.toText(bytes)
                                    if (table.getOrNull(index)?.address == entry.address)
                                        table[index] = entry.copy(label = editLabel.trim().ifBlank { entry.label }, type = editType, value = editValue, lockedValue = null)
                                    logText += "Refreshed 0x${entry.address.toString(16)}\\n"
                                }
                            } catch (e: Exception) { captureError("Refresh entry", e) }
                        }
                    }) { Text("Refresh") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        val c = conn; val p = pid; val bytes = editType.encode(editValue.trim())
                        if (c == null || p == null) logText += "Connect to the game before writing.\\n"
                        else if (bytes == null) logText += "Invalid value for ${editType.label}.\\n"
                        else scope.launch {
                            try {
                                val ok = withContext(Dispatchers.IO) { c.writeMemory(p, entry.address, bytes) }
                                if (ok && table.getOrNull(index)?.address == entry.address) {
                                    table[index] = entry.copy(label = editLabel.trim().ifBlank { entry.label }, type = editType, value = editValue.trim(), lockedValue = null)
                                    logText += "Wrote ${editValue.trim()} to 0x${entry.address.toString(16)}\\n"
                                } else logText += "PS5Debug rejected write at 0x${entry.address.toString(16)}\\n"
                            } catch (e: Exception) { captureError("Write value", e) }
                        }
                    }) { Text("Write") }
                    Button(onClick = {
                        if (entry.lockedValue != null) table[index] = entry.copy(label = editLabel.trim().ifBlank { entry.label }, type = editType, value = editValue.trim(), lockedValue = null)
                        else if (editType.encode(editValue.trim()) == null) logText += "Enter a valid value before freezing.\\n"
                        else table[index] = entry.copy(label = editLabel.trim().ifBlank { entry.label }, type = editType, value = editValue.trim(), lockedValue = editValue.trim())
                    }) { Text(if (entry.lockedValue == null) "Freeze" else "Unfreeze") }
                    OutlinedButton(onClick = { table.removeAt(index) }) { Text("Delete") }
                }
            }
            Divider()
        }

        Spacer(Modifier.height(12.dp))
        Text("6. Save and load · $gameFileKey.json", style = MaterialTheme.typography.titleMedium)
        Row {
            Button(onClick = {
                try { gameCheatFile.writeText(CheatFile.toJson(table.toList())); logText += "Saved ${table.size} entries\n" }
                catch (e: Exception) { logText += "Save failed: ${e.message}\n" }
            }) { Text("Save table") }
            Button(onClick = {
                try {
                    val file = gameCheatFile
                    if (!file.exists()) { logText += "No saved file yet.\n"; return@Button }
                    table.clear(); table.addAll(CheatFile.fromJson(file.readText())); logText += "Loaded ${table.size} entries\n"
                } catch (e: Exception) { logText += "Load failed: ${e.message}\n" }
            }) { Text("Load table") }
        }

        // 7. AI help (optional, bring your own provider key).
        Spacer(Modifier.height(12.dp))
        Text("7. AI Engineer (live scan-aware assistant)", style = MaterialTheme.typography.titleMedium)
        Button(onClick = {
            val nextIndex = (aiIndex + 1) % aiTypes.size
            val nextType = aiTypes[nextIndex]
            aiIndex = nextIndex
            aiModel = nextType.defaultModel
            aiBaseUrl = if (nextType == AiProviderType.OPENROUTER) {
                "https://openrouter.ai/api/v1"
            } else {
                "https://api.openai.com/v1"
            }
        }) { Text("Provider: ${aiType.label} (tap to change)") }
        OutlinedTextField(
            value = aiKey,
            onValueChange = { aiKey = it },
            label = { Text("API key (kept only while app is open)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(aiModel, { aiModel = it }, label = { Text("Model name") }, modifier = Modifier.fillMaxWidth())
        if (aiType == AiProviderType.OPENROUTER) {
            Text("OpenRouter endpoint: https://openrouter.ai/api/v1 · Auto-selected model", style = MaterialTheme.typography.bodySmall)
        } else if (aiType == AiProviderType.OPENAI_COMPATIBLE) {
            OutlinedTextField(aiBaseUrl, { aiBaseUrl = it }, label = { Text("Base URL (e.g. https://api.groq.com/openai/v1)") }, modifier = Modifier.fillMaxWidth())
        }
        if (aiType == AiProviderType.OPENROUTER) {
            OutlinedButton(
                enabled = !aiTesting && aiKey.isNotBlank(),
                onClick = {
                    aiTesting = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            try { AiClient().testOpenRouterKey(aiKey.trim()) }
                            catch (e: Exception) { "OpenRouter test failed: ${e.message ?: e.javaClass.simpleName}" }
                        }
                        logText += "$result\n"
                        aiTesting = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (aiTesting) "Testing OpenRouter key…" else "Test OpenRouter API key") }
        }
        OutlinedTextField(aiQuestion, { aiQuestion = it }, label = { Text("Describe the cheat you want (e.g. Infinite Health)") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            if (aiKey.isBlank()) { logText += "Enter an API key first.\n"; return@Button }
            if (aiQuestion.isBlank()) { logText += "Describe what you want to do first.\n"; return@Button }
            val settings = AiSettings(aiType, aiKey.trim(), aiModel.trim(), aiBaseUrl.trim())
            val candidateSummary = scanner?.candidates?.take(30)?.joinToString("\\n") { candidate ->
                "address=0x${candidate.address.toString(16)}, baseline=${type.toText(candidate.lastBytes)}, current=${type.toText(candidate.currentBytes)}"
            } ?: "No active scan candidates."
            val prompt = """
You are AI Cheat Engineer inside PS5 Cheat Finder, an offline single-player game research tool.
The user's goal: $aiQuestion

LIVE SESSION CONTEXT
Game/process metadata: $gameInfo
Connection: $status
PID: ${pid ?: "not found"}
Value type: ${type.label}
Compare mode selected in app: ${mode.label}
Candidate count: $count
Latest scan status: $scanMessage
Visible candidates (maximum 30):
$candidateSummary

Recent app log:
${logText.takeLast(7000)}

OPERATING RULES
- Treat scanner output as evidence, not proof. Never invent addresses, values, offsets, bytes, or successful results.
- Ask exactly ONE short question at a time when you need an in-game observation. Prefer asking the user to perform one simple action and report the displayed result.
- For numeric stats, explain a cautious scan sequence: exact first scan, then ask the user to change the stat and choose the appropriate comparison (increased/decreased/changed/unchanged or exact).
- When a value is not visible or is a game mechanic such as double jump, explain that a simple numeric scan may not identify the controlling logic. Suggest research or additional evidence instead of pretending it is solved.
- Interpret the live candidate list. If there are many candidates, recommend one next observation that will narrow them. If there are few, explain what additional validation is needed.
- Do not recommend writing/freezing every candidate. Do not call a candidate a verified cheat until the user has tested it and reported the result.
- Never claim to have executed a scan, written memory, tested a patch, or exported a cheat unless the app log confirms it.
- Keep the reply concise, conversational, and in the user's language (Hindi/Hinglish when the user writes that way).
- End with one clear next action for the user. Do not provide a long generic tutorial.
""".trimIndent()
            logText += "Asking ${aiType.label}...\n"
            scope.launch {
                val reply = withContext(Dispatchers.IO) { AiClient().ask(settings, prompt) }
                logText += "AI: $reply\n"
            }
        }) { Text("Ask AI") }

        val exporterAiSettings = if (aiKey.isNotBlank()) AiSettings(aiType, aiKey.trim(), aiModel.trim(), aiBaseUrl.trim()) else null
        CheatExporterPanel(aiSettings = exporterAiSettings) { line -> logText += line + "\n" }

        Spacer(Modifier.height(12.dp))
        Text("Log:\n$logText")
    }
}

 
private fun downloadUpdateApk(context: Context, url: String): File {
    val request = Request.Builder().url(url).header("Accept", "application/octet-stream").build()
    OkHttpClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IllegalStateException("Download failed (HTTP ${response.code})")
        val body = response.body ?: throw IllegalStateException("GitHub returned an empty APK")
        val file = File(context.cacheDir, "updates/PS5CheatFinder-update.apk")
        file.parentFile?.mkdirs()
        body.byteStream().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        if (file.length() < 100_000) {
            file.delete()
            throw IllegalStateException("Downloaded file is too small to be a valid APK")
        }
        return file
    }
}
