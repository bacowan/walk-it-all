package dev.walkitall.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateUtils
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.walkitall.core.AreaStats
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WalkItAllTheme { WalkItAllApp() } }
    }

    // How smoothly the screens draw. The map draws itself elsewhere and isn't counted.
    private var frames = 0
    private var slow = 0
    private var frozen = 0
    private val frameTimes = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        val ms = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000
        frames++
        if (ms > 32) slow++
        if (ms > 700) frozen++
    }

    override fun onStart() {
        super.onStart()
        if (Diagnostics.enabled) window.addOnFrameMetricsAvailableListener(frameTimes, Handler(Looper.getMainLooper()))
    }

    override fun onStop() {
        if (Diagnostics.enabled) {
            window.removeOnFrameMetricsAvailableListener(frameTimes)
            val r = Runtime.getRuntime()
            Diagnostics.log("app left", "frames" to frames, "slow" to slow, "frozen" to frozen, "memoryMB" to (r.totalMemory() - r.freeMemory()) / 1_000_000)
            frames = 0; slow = 0; frozen = 0
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        AutoRecord.apply(this) // permissions may have been changed in the system settings
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    Map("Map", Icons.Default.Place),
    Areas("Areas", Icons.Default.Star),
    Walks("Walks", Icons.AutoMirrored.Filled.List),
    Settings("Settings", Icons.Default.Settings),
}

@Composable
private fun WalkItAllApp(vm: MainViewModel = viewModel()) {
    var tab by rememberSaveable { mutableStateOf(Tab.Map) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.message.value = null }
    }
    BackHandler(tab != Tab.Map) { tab = Tab.Map }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                for (t in Tab.entries) NavigationBarItem(tab == t, { tab = t }, { Icon(t.icon, null) }, label = { Text(t.label) })
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
            // The map stays underneath, so that it keeps its place and need not load again.
            MapScreen(vm)
            if (tab != Tab.Map) Surface(Modifier.fillMaxSize()) {
                Column(Modifier.statusBarsPadding()) {
                    Text(tab.label, Modifier.padding(16.dp), style = MaterialTheme.typography.headlineMedium)
                    when (tab) {
                        Tab.Areas -> AreasScreen(vm) { tab = Tab.Map }
                        Tab.Walks -> WalksScreen(vm)
                        else -> SettingsScreen()
                    }
                }
            }
        }
    }
}

@Composable
private fun MapScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val mode by vm.mode.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val roads by vm.roads.collectAsStateWithLifecycle()
    val walked by vm.walked.collectAsStateWithLifecycle()
    val live by WalkService.live.collectAsStateWithLifecycle()
    val recording by WalkService.recording.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val districts by vm.districts.collectAsStateWithLifecycle()
    var recenter by remember { mutableIntStateOf(0) }
    var naming by remember { mutableStateOf(false) }
    var permissions by rememberPermissions()
    BackHandler(mode != Mode.Browse || selected != null) {
        if (mode != Mode.Browse) vm.mode.value = Mode.Browse else vm.select(null)
    }

    val draft = (mode as? Mode.Draw)?.points.orEmpty()
    // Remembered by id: measuring makes a new Area object, which must not move the map again.
    val region = remember(selected?.id) { selected?.region }

    Box(Modifier.fillMaxSize()) {
        WalkMap(roads, walked, live, region, draft, permissions.location, recenter, vm::onView, vm::onTap, Modifier.fillMaxSize())

        Column(Modifier.statusBarsPadding().padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!permissions.all) PermissionCard(permissions) { permissions = AutoRecord.permissions(context) }
            if (recording) Notice("Recording your walk")
            status?.let { Notice(it, busy = true) }
            when (mode) {
                Mode.PickDistrict -> Notice("Tap a place to see the districts it belongs to")
                is Mode.Draw -> Notice("Tap the map to mark the corners of your area")
                Mode.Browse -> Unit
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
                MapCredit(Modifier.weight(1f, fill = false))
                if (permissions.location) SmallFloatingActionButton({ recenter++ }) {
                    Icon(Icons.Default.LocationOn, "Show my location")
                }
            }
            val area = selected
            when {
                mode is Mode.Draw -> ButtonRow {
                    TextButton({ vm.mode.value = Mode.Browse }) { Text("Cancel") }
                    TextButton(vm::undoPoint, enabled = draft.isNotEmpty()) { Text("Undo") }
                    Button({ naming = true }, enabled = draft.size >= 3) { Text("Done") }
                }
                mode == Mode.PickDistrict -> ButtonRow { TextButton({ vm.mode.value = Mode.Browse }) { Text("Cancel") } }
                area != null -> AreaCard(area, vm)
                else -> ButtonRow {
                    FilledTonalButton({ vm.mode.value = Mode.PickDistrict }) { Text("Pick district") }
                    FilledTonalButton({ vm.mode.value = Mode.Draw() }) { Text("Draw area") }
                }
            }
        }
    }

    if (naming) NameDialog({ naming = false }) { naming = false; vm.saveDrawing(it) }
    districts?.let { list ->
        AlertDialog(
            onDismissRequest = { vm.districts.value = null },
            confirmButton = { TextButton({ vm.districts.value = null }) { Text("Cancel") } },
            title = { Text("Which area?") },
            text = {
                LazyColumn {
                    items(list) { d ->
                        ListItem(
                            { Text(d.name) }, Modifier.clickable { vm.pick(d) },
                            supportingContent = { Text("${d.detail}, about ${km(d.spanMeters)} across") },
                        )
                    }
                }
            },
        )
    }
}

/** The credit that the map's licences require. It stands above the controls, so that nothing covers it. */
@Composable
internal fun MapCredit(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Text(
        "© OpenStreetMap · © OpenMapTiles · OpenFreeMap",
        modifier
            // The map is light whatever the theme, so these colours are fixed.
            .background(Color.White.copy(alpha = 0.8f), RoundedCornerShape(4.dp))
            .clickable {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")))
                } catch (_: ActivityNotFoundException) { // no browser
                }
            }
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color(0xFF333333),
        style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun ButtonRow(content: @Composable () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun Notice(text: String, busy: Boolean = false) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(12.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** The permissions as state, read again whenever the app comes back to the front. */
@Composable
internal fun rememberPermissions(): MutableState<Permissions> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(AutoRecord.permissions(context)) }
    LifecycleResumeEffect(Unit) {
        state.value = AutoRecord.permissions(context)
        onPauseOrDispose { }
    }
    return state
}

/** Asks for what [permissions] lacks, one step at a time. [onChange] must read them again. */
@Composable
internal fun PermissionCard(permissions: Permissions, onChange: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val background = permissions.foreground
    val needed = when {
        background -> listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else -> AutoRecord.foreground
    }
    // How often this step was answered without granting it.
    var refused by rememberSaveable(background) { mutableIntStateOf(0) }

    fun openSettings() = context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
    )
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        AutoRecord.apply(context)
        val now = AutoRecord.permissions(context)
        if (if (background) !now.background else !now.foreground) {
            // After two refusals the system no longer asks, and only its settings page is left.
            val missing = buildList {
                if (background) add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                if (!now.location) add(Manifest.permission.ACCESS_FINE_LOCATION)
                if (!now.activity) add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            val willAskAgain = activity != null && missing.any(activity::shouldShowRequestPermissionRationale)
            if (refused > 0 && !willAskAgain) openSettings()
            refused++
        }
        onChange()
    }

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (background) "Allow location all the time" else "Set up automatic recording", style = MaterialTheme.typography.titleMedium)
            Text(
                if (background) "Walks start while the app is closed, so choose “Allow all the time” on the next screen. Your location stays on this phone and in your own backup."
                else "Walk It All notices when you start walking and records the roads you take. It needs your precise location and physical activity.",
            )
            if (!background && refused > 0) {
                val missing = listOfNotNull("precise location".takeIf { !permissions.location }, "physical activity".takeIf { !permissions.activity })
                Text("Still needed: ${missing.joinToString(" and ")}", color = MaterialTheme.colorScheme.error)
            }
            Row {
                Button({ request.launch(needed.toTypedArray()) }) { Text("Continue") }
                if (refused > 0) TextButton(::openSettings) { Text("Open app settings") }
            }
        }
    }
}

@Composable
internal fun AreaCard(a: Area, vm: MainViewModel) {
    var deleting by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(a.name, style = MaterialTheme.typography.titleMedium)
            Progress(a.stats, large = true)
            Row(Modifier.fillMaxWidth(), Arrangement.End) {
                TextButton({ deleting = true }) { Text("Delete") }
                TextButton({ vm.refresh(a) }) { Text("Update roads") }
                TextButton({ vm.select(null) }) { Text("Close") }
            }
        }
    }
    if (deleting) ConfirmDelete("Delete ${a.name}?", "Your walks are kept.", { deleting = false }) { vm.deleteArea(a) }
}

@Composable
private fun Progress(s: AreaStats?, large: Boolean = false) {
    if (s == null) {
        Text("Waiting for road data")
        return
    }
    if (s.totalMeters == 0.0) {
        Text("No walkable roads here")
        return
    }
    Text(percent(s.fraction), style = if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleLarge)
    LinearProgressIndicator({ s.fraction.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 6.dp))
    Text("${km(s.walkedMeters)} of ${km(s.totalMeters)} walked")
}

@Composable
private fun NameDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name this area") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        confirmButton = { TextButton({ onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ConfirmDelete(title: String, text: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton({ onDismiss(); onDelete() }) { Text("Delete") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun AreasScreen(vm: MainViewModel, onOpen: () -> Unit) {
    val areas by vm.areas.collectAsStateWithLifecycle()
    if (areas.isEmpty()) Text("Pick a district or draw an area on the map to see how much of it you have walked.", Modifier.padding(16.dp))
    LazyColumn {
        items(areas, key = { it.id }) { a ->
            Card({ vm.select(a.id); onOpen() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium)
                    Progress(a.stats)
                }
            }
        }
    }
}

@Composable
internal fun WalksScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val walks by vm.walks.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<Walk?>(null) }
    if (walks.isEmpty()) Text("Your walks will appear here. Recording starts by itself a minute or so after you set off.", Modifier.padding(16.dp))
    LazyColumn {
        items(walks, key = { it.id }) { w ->
            ListItem(
                { Text(DateUtils.formatDateTime(context, w.start, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_TIME)) },
                supportingContent = {
                    Text(if (w.state == Store.MATCHED) "${km(w.meters)}, ${(w.end - w.start) / 60_000} min" else "Waiting to be matched to the map")
                },
                trailingContent = { IconButton({ deleting = w }) { Icon(Icons.Default.Delete, "Delete walk") } },
            )
            HorizontalDivider()
        }
    }
    deleting?.let { w ->
        ConfirmDelete("Delete this walk?", "Roads you walked only on this walk turn grey again. It is removed from your backup too.", { deleting = null }) { vm.deleteWalk(w) }
    }
}

@Composable
internal fun SettingsScreen() {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val version by app.store.version.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(app.prefs.autoRecord) }
    var backup by remember { mutableStateOf(app.prefs.backupOn) }
    // Read again whenever the backup worker reports back.
    val last = remember(version, backup) { app.prefs.lastBackup }
    var error by remember(version) { mutableStateOf(app.prefs.backupError) }

    fun connected() {
        app.prefs.backupOn = true
        app.prefs.backupError = null
        error = null
        backup = true
        Work.backUp(context)
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) connected() else error = "Google sign-in was cancelled or refused"
    }
    fun connect() {
        scope.launch {
            try {
                val r = DriveBackup.authorize(context)
                val ask = r.pendingIntent
                if (r.hasResolution() && ask != null) consent.launch(IntentSenderRequest.Builder(ask.intentSender).build()) else connected()
            } catch (e: IOException) {
                error = e.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                error = e.message
            }
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingSwitch("Record walks automatically", "Uses GPS only while you are walking", auto) {
            auto = it
            app.prefs.autoRecord = it
            AutoRecord.apply(context)
        }
        HorizontalDivider()
        SettingSwitch("Back up to Google Drive", "Walks and areas, in a private folder only this app can read", backup) {
            if (it) connect() else { app.prefs.backupOn = false; backup = false }
        }
        if (backup) {
            Text(if (last == 0L) "Not backed up yet" else "Last backup ${DateUtils.getRelativeTimeSpanString(last)}")
            FilledTonalButton({ connect() }) { Text("Sync now") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text("Turning this on also restores walks and areas from an earlier backup.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        if (Diagnostics.enabled) {
            DiagnosticsSection()
            HorizontalDivider()
        }
        About()
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun DiagnosticsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }
    Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
    Text(
        "This test version keeps a log of speed, warnings, crashes and recording. It includes when you walked, how far, and your phone model, " +
            "but not where. Nothing is sent unless you share it.",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton({
            busy = true
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) { Diagnostics.report(context.app) }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(null, uri) // carries the permission through the chooser
                    context.startActivity(Intent.createChooser(send, "Share diagnostic report"))
                } finally {
                    busy = false
                }
            }
        }, enabled = !busy) { Text("Share report") }
        TextButton({ Diagnostics.clear(); cleared = true }, enabled = !cleared) { Text(if (cleared) "Log cleared" else "Clear log") }
    }
}

@Composable
private fun ColumnScope.About() {
    Text("About the map", style = MaterialTheme.typography.titleMedium)
    Text("Map data © OpenStreetMap contributors, under the Open Database License. Map tiles by OpenFreeMap.")
    Text(
        "To fetch roads and districts, the app sends the map squares around your walks, the part of the map you look at, and places you tap to the " +
            "public OpenStreetMap servers. Your recorded tracks are never sent there.",
    )
}

@Composable
private fun SettingSwitch(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    ListItem({ Text(title) }, supportingContent = { Text(detail) }, trailingContent = { Switch(on, onChange) })
}

private fun km(m: Double) = String.format(Locale.getDefault(), if (m < 99_950) "%.1f km" else "%.0f km", m / 1000)

/** Rounds down, so that 100% means all of it. */
private fun percent(f: Double) = String.format(Locale.getDefault(), "%.1f%%", kotlin.math.floor(f * 1000 + 1e-6) / 10)
