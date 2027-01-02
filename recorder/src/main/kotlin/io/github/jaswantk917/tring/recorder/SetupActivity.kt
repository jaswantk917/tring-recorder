package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.PhoneCallback
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Voicemail
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything to configure in Tring++, laid out using the shared suite Settings grammar. */
class SetupActivity : ComponentActivity() {
    private var resumed by mutableIntStateOf(0)
    private var pendingSystemDelete: List<Recording> = emptyList()
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pending = pendingSystemDelete
        pendingSystemDelete = emptyList()
        if (result.resultCode == Activity.RESULT_OK && pending.isNotEmpty()) {
            Cleanup.finishConfirmedDelete(this, pending)
        }
        resumed++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Shell.start(applicationContext)
        setContent {
            RecorderTheme {
                SetupPage(
                    resumed = resumed,
                    onBack = ::finish,
                    ask = { requestPermissions(arrayOf(it), 1) },
                    onRequestSystemDelete = ::requestSystemDelete,
                )
            }
        }
    }

    private fun requestSystemDelete(recordings: List<Recording>) {
        if (recordings.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        pendingSystemDelete = recordings
        val ask = MediaStore.createDeleteRequest(contentResolver, recordings.map { it.uri })
        deleteRequest.launch(IntentSenderRequest.Builder(ask.intentSender).build())
    }

    override fun onResume() {
        super.onResume()
        Shell.refresh()
        resumed++
    }

    @Deprecated("Deprecated in ComponentActivity")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        resumed++
    }
}

private const val REPO = "https://github.com/jaswantk917/tring-recorder"
private const val SHIZUKU = "moe.shizuku.privileged.api"
private const val SHIZUKU_PAGE = "https://shizuku.rikka.app/download/"

@Composable
internal fun SetupPage(
    resumed: Int,
    onBack: () -> Unit,
    ask: (String) -> Unit,
    onRequestSystemDelete: (List<Recording>) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bars = WindowInsets.systemBars.asPaddingValues()
    val density = LocalDensity.current
    val surface = MaterialTheme.colorScheme.surface
    val scroll = rememberScrollState()
    val lifted by animateFloatAsState(if (scroll.value > 0) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "bar")
    var barHeight by remember { mutableStateOf(64.dp) }

    fun open(intent: Intent) = runCatching { context.startActivity(intent) }
    fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val mic = remember(resumed) { granted(Manifest.permission.RECORD_AUDIO) }
    val notes = remember(resumed) { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS) }
    val service = remember(resumed) { recorderOn(context) }
    val contacts = remember(resumed) { granted(Manifest.permission.READ_CONTACTS) }
    var modelIn by remember(resumed) { mutableStateOf(IndicModel.ready(context)) }
    var confirmRemove by remember { mutableStateOf(false) }
    var notifySaved by remember(resumed) { mutableStateOf(Auto.notifySaved(context)) }
    var retention by remember(resumed) { mutableStateOf(Cleanup.retention(context)) }
    var expandedKey by remember { mutableStateOf<String?>(null) }
    var storageTick by remember { mutableIntStateOf(0) }
    var pendingRetention by remember { mutableStateOf<Pair<Retention, List<Recording>>?>(null) }
    var cleanUpOpen by remember { mutableStateOf(false) }

    remember(context) { UiPrefs.ensureLoaded(context) }
    val storage by produceState<Recordings.StorageStats?>(null, resumed, storageTick) {
        value = withContext(Dispatchers.IO) { Recordings.storageStats(context) }
    }

    fun deleteNow(targets: List<Recording>) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { Cleanup.deleteRecordings(context, targets) }
            storageTick++
            if (result.needsConfirmation.isNotEmpty()) {
                onRequestSystemDelete(result.needsConfirmation)
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = surface) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .edgeBlur(top = { barHeight }, bottom = bars.calculateBottomPadding() + 24.dp)
                    .verticalScroll(scroll)
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = barHeight + 4.dp,
                        bottom = bars.calculateBottomPadding() + 36.dp,
                    ),
            ) {
                Text(
                    "Settings",
                    style = MaterialTheme.typography.displaySmallEmphasized,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )

                LookSection(
                    expanded = expandedKey == "font",
                    onToggleFont = { expandedKey = if (expandedKey == "font") null else "font" },
                )
                TringCompanionSection(resumed)
                RecordingSection(
                    resumed = resumed,
                    mic = mic,
                    notes = notes,
                    notifySaved = notifySaved,
                    contacts = contacts,
                    service = service,
                    ask = ask,
                    open = ::open,
                )
                ScreeningSection(resumed = resumed, mic = mic, ask = ask, open = ::open)
                CallAssistSection(resumed = resumed, open = ::open)
                AfterCallSection(
                    notifySaved = notifySaved,
                    onNotifySavedChange = { next ->
                        notifySaved = next
                        Auto.setNotifySaved(context, next)
                    },
                )
                MoreSection(
                    storage = storage,
                    retention = retention,
                    expandedKey = expandedKey,
                    onToggleExpand = { key -> expandedKey = if (expandedKey == key) null else key },
                    onSelectRetention = { next ->
                        expandedKey = null
                        if (next == Retention.Off) {
                            Cleanup.setRetention(context, Retention.Off)
                            retention = Retention.Off
                        } else {
                            scope.launch {
                                val old = withContext(Dispatchers.IO) {
                                    Cleanup.expired(Recordings.list(context), next, System.currentTimeMillis())
                                }
                                if (old.isEmpty()) {
                                    Cleanup.setRetention(context, next)
                                    retention = next
                                } else {
                                    pendingRetention = next to old
                                }
                            }
                        }
                    },
                    onOpenCleanUp = { cleanUpOpen = true },
                    modelIn = modelIn,
                    onRemoveModel = { confirmRemove = true },
                    onBack = onBack,
                    open = ::open,
                )
                SuiteFooter("Tring++ ${BuildConfig.VERSION_NAME} · On-device · Open source")
            }

            // Pinned see-through blurred top bar matching RecordingDetail: Back never scrolls off-screen
            Row(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { barHeight = with(density) { it.height.toDp() } }
                    .drawBehind {
                        drawRect(
                            Brush.verticalGradient(
                                0f to surface.copy(alpha = 0.85f),
                                0.65f to surface.copy(alpha = 0.65f + 0.2f * lifted),
                                1f to surface.copy(alpha = 0.45f * lifted),
                            ),
                        )
                    }
                    .padding(top = bars.calculateTopPadding())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(
                    "Settings",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp).alpha(lifted),
                )
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove the clearer model?") },
            text = { Text("Transcripts it wrote stay. Getting it again is another ${IndicModel.SIZE / 1_000_000} MB download.") },
            confirmButton = {
                TextButton(onClick = {
                    IndicModel.delete(context)
                    modelIn = false
                    confirmRemove = false
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep") } },
        )
    }

    pendingRetention?.let { (next, old) ->
        val bytes = remember(old) { Cleanup.totalBytes(old) }
        val noun = if (old.size == 1) "recording" else "recordings"
        AlertDialog(
            onDismissRequest = { pendingRetention = null },
            title = { Text("Delete ${old.size} older $noun?") },
            text = {
                Text(
                    "${old.size} $noun older than ${next.label} (${CallSearch.formatStorageBytes(bytes)}) will be deleted now, and future ones automatically.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRetention = null
                    Cleanup.setRetention(context, next)
                    retention = next
                    deleteNow(old)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingRetention = null }) { Text("Cancel") } },
        )
    }

    if (cleanUpOpen) {
        CleanUpDialog(
            onDelete = { targets ->
                cleanUpOpen = false
                deleteNow(targets)
            },
            onDismiss = { cleanUpOpen = false },
        )
    }
}

@Composable
private fun LookSection(
    expanded: Boolean,
    onToggleFont: () -> Unit,
) {
    val context = LocalContext.current
    val darkMode by UiPrefs.darkMode.collectAsState()
    val palette by UiPrefs.palette.collectAsState()
    val amoled by UiPrefs.amoled.collectAsState()
    val font by UiPrefs.font.collectAsState()
    val blur by UiPrefs.blur.collectAsState()

    val showPureBlack = darkMode != DarkMode.LIGHT
    val effectiveDark = darkMode.isDark()
    val palettes = remember(context, effectiveDark) {
        RecorderPalette.entries
            .filter { it != RecorderPalette.Wallpaper || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
            .map { PaletteOption(it, it.displayName, it.colorScheme(context, effectiveDark)) }
    }

    SettingsSectionLabel("Look")
    SettingsGroup {
        SettingsCard(position = CardPosition.TOP) {
            ThemeModeStrip(
                selected = darkMode,
                onSelect = { UiPrefs.setDarkMode(context, it) },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            )
            PaletteSwatchStrip(
                options = palettes,
                selected = palette,
                onSelect = { UiPrefs.setPalette(context, it) },
            )
        }

        if (showPureBlack) {
            SettingsSwitchRow(
                icon = Icons.Rounded.DarkMode,
                title = "Pure black",
                checked = amoled,
                position = CardPosition.MIDDLE,
                onChange = { UiPrefs.setAmoled(context, it) },
            )
        }

        SettingsChoiceRow(
            icon = Icons.Rounded.TextFields,
            title = "Font",
            selected = font,
            options = AppFont.entries,
            valueLabel = { it.label },
            optionLabel = { it.label },
            expanded = expanded,
            position = CardPosition.MIDDLE,
            onToggleExpand = onToggleFont,
            onSelect = { next ->
                UiPrefs.setFont(context, next)
                onToggleFont()
            },
        )

        SettingsSwitchRow(
            icon = Icons.Rounded.BlurOn,
            title = "Edge blur",
            checked = blur,
            position = CardPosition.BOTTOM,
            onChange = { UiPrefs.setBlur(context, it) },
        )
    }
}

@Composable
private fun TringCompanionSection(resumed: Int) {
    val context = LocalContext.current
    val installed = remember(resumed) { TringLink.isInstalled(context) }

    SettingsSectionLabel("Tring")
    SettingsGroup {
        if (installed) {
            SettingsActionRow(
                icon = Icons.Rounded.Call,
                title = "Tring phone app",
                trailingText = "Open",
                position = CardPosition.SINGLE,
                badgeColor = MaterialTheme.colorScheme.primaryContainer,
                badgeIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { TringLink.openTring(context) },
            )
        } else {
            SettingsActionRow(
                icon = Icons.Rounded.Call,
                title = "Install Tring",
                subtitle = "Required for in-call controls",
                trailingText = "Play Store",
                position = CardPosition.TOP,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                badgeColor = MaterialTheme.colorScheme.tertiary,
                badgeIconColor = MaterialTheme.colorScheme.onTertiary,
                onClick = { TringLink.openPlayStore(context) },
            )
            SettingsActionRow(
                icon = Icons.Rounded.Code,
                title = "Tring on GitHub",
                trailingText = "APK",
                position = CardPosition.BOTTOM,
                onClick = { TringLink.openGitHub(context) },
            )
        }
    }
}

@Composable
private fun RecordingSection(
    resumed: Int,
    mic: Boolean,
    notes: Boolean,
    notifySaved: Boolean,
    contacts: Boolean,
    service: Boolean,
    ask: (String) -> Unit,
    open: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val shell by Shell.status.collectAsState()
    val shizukuReady = shell == Shell.Status.Ready
    val shizukuInstalled = remember(resumed) {
        runCatching { context.packageManager.getPackageInfo(SHIZUKU, 0) }.isSuccess
    }

    fun openShizuku() {
        if (shell == Shell.Status.NeedsPermission) {
            Shell.askPermission()
        } else {
            val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU)
            open(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_PAGE)))
        }
    }

    val rows = buildList<@Composable (CardPosition) -> Unit> {
        when {
            shizukuReady -> {
                add { pos ->
                    SettingsActionRow(
                        icon = Icons.Rounded.Mic,
                        title = "Call recording",
                        subtitle = "Two-sided via Shizuku",
                        trailingText = "On",
                        position = pos,
                        badgeColor = MaterialTheme.colorScheme.primaryContainer,
                        badgeIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = ::openShizuku,
                    )
                }
                if (service) {
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.AccessibilityNew,
                            title = "Turn off Accessibility",
                            subtitle = "Not needed with Shizuku · fixes GPay & banking",
                            trailingText = "Open",
                            position = pos,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            badgeColor = MaterialTheme.colorScheme.tertiary,
                            badgeIconColor = MaterialTheme.colorScheme.onTertiary,
                            onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        )
                    }
                }
            }

            mic && service -> {
                add { pos ->
                    SettingsActionRow(
                        icon = Icons.Rounded.Mic,
                        title = "Call recording",
                        trailingText = "On · Accessibility",
                        position = pos,
                        badgeColor = MaterialTheme.colorScheme.primaryContainer,
                        badgeIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    )
                }
                if (shell != Shell.Status.NoCallAudio) {
                    val actionable = shell == Shell.Status.NotRunning || shell == Shell.Status.NeedsPermission
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.Shield,
                            title = "Switch to Shizuku",
                            subtitle = if (shell == Shell.Status.Starting) "Connecting…" else "2-sided audio · no Accessibility",
                            trailingText = when (shell) {
                                Shell.Status.NeedsPermission -> "Allow"
                                Shell.Status.NotRunning -> if (shizukuInstalled) "Open" else "Get"
                                else -> null
                            },
                            enabled = actionable,
                            showChevron = actionable,
                            position = pos,
                            onClick = ::openShizuku,
                        )
                    }
                }
            }

            else -> {
                val shizukuActionable = shell == Shell.Status.NotRunning || shell == Shell.Status.NeedsPermission
                val shizukuBlocked = shell == Shell.Status.NoCallAudio
                add { pos ->
                    SettingsActionRow(
                        icon = if (shizukuBlocked) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.Shield,
                        title = "Shizuku",
                        subtitle = when (shell) {
                            Shell.Status.NotRunning,
                            Shell.Status.NeedsPermission,
                            -> "Two-sided audio · avoids GPay blocks"
                            Shell.Status.Starting -> "Connecting…"
                            Shell.Status.NoCallAudio -> "Device won't share call audio"
                            Shell.Status.Ready -> "Two-sided via Shizuku"
                        },
                        trailingText = when (shell) {
                            Shell.Status.NeedsPermission -> "Allow"
                            Shell.Status.NotRunning -> if (shizukuInstalled) "Open" else "Get"
                            else -> null
                        },
                        enabled = shizukuActionable,
                        showChevron = shizukuActionable,
                        position = pos,
                        containerColor = if (shizukuActionable) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        badgeColor = when {
                            shizukuBlocked -> MaterialTheme.colorScheme.errorContainer
                            shizukuActionable -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        badgeIconColor = when {
                            shizukuBlocked -> MaterialTheme.colorScheme.onErrorContainer
                            shizukuActionable -> MaterialTheme.colorScheme.onTertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        onClick = ::openShizuku,
                    )
                }
                if (!mic) {
                    val micUrgent = shizukuBlocked || service
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.Mic,
                            title = "Microphone",
                            subtitle = if (micUrgent) "Required for Accessibility recording" else "For Accessibility fallback",
                            trailingText = "Allow",
                            position = pos,
                            containerColor = if (micUrgent) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            badgeColor = if (micUrgent) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            badgeIconColor = if (micUrgent) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = { ask(Manifest.permission.RECORD_AUDIO) },
                        )
                    }
                }
                if (!service) {
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.AccessibilityNew,
                            title = "Accessibility",
                            subtitle = "Fallback if not using Shizuku",
                            trailingText = "Open",
                            position = pos,
                            containerColor = if (shizukuBlocked) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            badgeColor = if (shizukuBlocked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            badgeIconColor = if (shizukuBlocked) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        )
                    }
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.Info,
                            title = "App info",
                            subtitle = "Allow restricted settings if greyed out",
                            trailingText = "Open",
                            position = pos,
                            onClick = {
                                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                            },
                        )
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notes && notifySaved) {
            add { pos ->
                SettingsActionRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Notifications",
                    subtitle = "Alert when calls save",
                    trailingText = "Allow",
                    position = pos,
                    onClick = { ask(Manifest.permission.POST_NOTIFICATIONS) },
                )
            }
        }
        if (!contacts) {
            add { pos ->
                SettingsActionRow(
                    icon = Icons.Rounded.Contacts,
                    title = "Contacts",
                    subtitle = "Show caller names",
                    trailingText = "Allow",
                    position = pos,
                    onClick = { ask(Manifest.permission.READ_CONTACTS) },
                )
            }
        }
    }

    SettingsSectionLabel("Recording")
    SettingsGroup {
        rows.forEachIndexed { idx, row -> row(cardPosition(idx, rows.size)) }
    }
}

@Composable
private fun ScreeningSection(
    resumed: Int,
    mic: Boolean,
    ask: (String) -> Unit,
    open: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val shell by Shell.status.collectAsState()
    val supported = remember { Screening.supported(context) }
    var voice by remember(resumed) { mutableStateOf(Greeting.ready(context)) }
    var making by remember { mutableStateOf(false) }
    var noVoice by remember { mutableStateOf(false) }
    var on by remember(resumed) { mutableStateOf(Screening.isOn(context)) }
    var voicemail by remember(resumed) { mutableStateOf(Screening.voicemailOn(context)) }
    var tryUntil by remember(resumed) { mutableLongStateOf(Screening.tryUntil(context) ?: 0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val connected = shell == Shell.Status.Ready

    LaunchedEffect(connected, resumed) {
        if (connected && !voice) {
            making = true
            voice = Greeting.prepare(context)
            noVoice = !voice
            making = false
        }
    }
    LaunchedEffect(tryUntil) {
        while (tryUntil > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
        now = System.currentTimeMillis()
    }

    val ready = supported && mic && connected && voice

    SettingsSectionLabel("Screening")
    SettingsGroup {
        if (!supported) {
            SettingsInfoRow(
                icon = Icons.Rounded.ErrorOutline,
                title = "Not supported",
                subtitle = "On-device speech unavailable",
                trailingText = "Off",
                position = CardPosition.SINGLE,
                badgeColor = MaterialTheme.colorScheme.errorContainer,
                badgeIconColor = MaterialTheme.colorScheme.onErrorContainer,
            )
            return@SettingsGroup
        }

        if (!ready) {
            val prereqs = buildList<@Composable (CardPosition) -> Unit> {
                if (!mic) {
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.Mic,
                            title = "Microphone",
                            subtitle = "Required for screening",
                            trailingText = "Allow",
                            position = pos,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            badgeColor = MaterialTheme.colorScheme.tertiary,
                            badgeIconColor = MaterialTheme.colorScheme.onTertiary,
                            onClick = { ask(Manifest.permission.RECORD_AUDIO) },
                        )
                    }
                }
                if (!connected) {
                    add { pos ->
                        ShizukuPrereqRow(
                            shell = shell,
                            position = pos,
                            open = open,
                        )
                    }
                }
                if (connected && !voice) {
                    add { pos ->
                        SettingsActionRow(
                            icon = Icons.Rounded.RecordVoiceOver,
                            title = if (making) "Preparing greeting…" else "Hindi voice",
                            subtitle = if (noVoice) "Add in text-to-speech settings" else null,
                            trailingText = if (noVoice) "Open" else null,
                            enabled = noVoice,
                            showChevron = noVoice,
                            position = pos,
                            containerColor = if (noVoice) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            badgeColor = if (noVoice) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            badgeIconColor = if (noVoice) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = { open(Intent("com.android.settings.TTS_SETTINGS")) },
                        )
                    }
                }
            }
            prereqs.forEachIndexed { idx, row -> row(cardPosition(idx, prereqs.size)) }
            return@SettingsGroup
        }

        SettingsSwitchRow(
            icon = Icons.Rounded.Shield,
            title = "Screen strangers",
            checked = on,
            position = CardPosition.TOP,
            onChange = { next ->
                on = next
                Screening.setOn(context, next)
            },
        )

        VoicemailRow(
            on = voicemail,
            position = CardPosition.MIDDLE,
            onChange = { next ->
                voicemail = next
                Screening.setVoicemail(context, next)
            },
        )

        val left = ((tryUntil - now) / 1_000).coerceAtLeast(0)
        AnimatedContent(left > 0, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "try") { waiting ->
            if (waiting) {
                SettingsCard(position = CardPosition.MIDDLE) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LoadingIndicator(Modifier.size(32.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Call this phone · %d:%02d".format(left / 60, left % 60),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "Screens the next incoming call",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = {
                            Screening.cancelTry(context)
                            tryUntil = 0
                        }) { Text("Cancel") }
                    }
                }
            } else {
                SettingsActionRow(
                    icon = Icons.AutoMirrored.Rounded.PhoneCallback,
                    title = "Test screening",
                    subtitle = "Screens your next call, even from contacts",
                    trailingText = "Arm",
                    position = CardPosition.MIDDLE,
                    onClick = {
                        Screening.tryNext(context)
                        now = System.currentTimeMillis()
                        tryUntil = Screening.tryUntil(context) ?: 0
                    },
                )
            }
        }

        CallerHears(
            position = CardPosition.BOTTOM,
            mic = mic,
            askMic = { ask(Manifest.permission.RECORD_AUDIO) },
        )
    }
}

@Composable
private fun ShizukuPrereqRow(
    shell: Shell.Status,
    position: CardPosition,
    open: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val actionable = shell == Shell.Status.NotRunning || shell == Shell.Status.NeedsPermission
    val blocked = shell == Shell.Status.NoCallAudio
    val subtitle = when (shell) {
        Shell.Status.NotRunning -> "Start Shizuku to enable"
        Shell.Status.NeedsPermission -> "Allow Tring++ in Shizuku"
        Shell.Status.Starting -> "Connecting…"
        Shell.Status.NoCallAudio -> "Device won't share call audio"
        Shell.Status.Ready -> null
    }
    val action = when (shell) {
        Shell.Status.NotRunning -> "Open"
        Shell.Status.NeedsPermission -> "Allow"
        else -> null
    }
    SettingsActionRow(
        icon = if (blocked) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.Shield,
        title = if (blocked) "Call audio" else "Shizuku",
        subtitle = subtitle,
        trailingText = action,
        enabled = actionable,
        showChevron = actionable,
        position = position,
        containerColor = when {
            actionable -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        badgeColor = when {
            blocked -> MaterialTheme.colorScheme.errorContainer
            actionable -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
        badgeIconColor = when {
            blocked -> MaterialTheme.colorScheme.onErrorContainer
            actionable -> MaterialTheme.colorScheme.onTertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        onClick = {
            if (shell == Shell.Status.NeedsPermission) {
                Shell.askPermission()
            } else {
                val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU)
                open(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_PAGE)))
            }
        },
    )
}

/** Active-call assistant: IVR Menu Organizer + Hold for Me toggle, prerequisites, and saved menu cache. */
@Composable
private fun CallAssistSection(resumed: Int, open: (Intent) -> Unit) {
    val context = LocalContext.current
    val haptics = rememberSettingsHaptics()
    val scope = rememberCoroutineScope()
    val shell by Shell.status.collectAsState()
    val connected = shell == Shell.Status.Ready
    val speechSupported = remember { Screening.supported(context) }
    val modelsIn = remember { CallAssist.modelsReady(context) }
    var on by remember(resumed) { mutableStateOf(CallAssist.isOn(context)) }
    var savedMenus by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(resumed) {
        savedMenus = withContext(Dispatchers.IO) { IvrCache(context).count() }
    }

    val rows = buildList<@Composable (CardPosition) -> Unit> {
        if (!connected) {
            add { pos -> ShizukuPrereqRow(shell = shell, position = pos, open = open) }
        }
        if (!speechSupported) {
            add { pos ->
                SettingsInfoRow(
                    icon = Icons.Rounded.GraphicEq,
                    title = "On-device speech",
                    subtitle = "Not supported on this device",
                    trailingText = "Off",
                    position = pos,
                    badgeColor = MaterialTheme.colorScheme.errorContainer,
                    badgeIconColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        if (!modelsIn) {
            add { pos ->
                SettingsInfoRow(
                    icon = Icons.Rounded.Memory,
                    title = "Hold model",
                    subtitle = "Missing from this build",
                    trailingText = "Off",
                    position = pos,
                    badgeColor = MaterialTheme.colorScheme.errorContainer,
                    badgeIconColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        add { pos ->
            SettingsSwitchRow(
                icon = Icons.Rounded.Dialpad,
                title = if (CallAssist.IVR_ENABLED) "IVR & Hold for Me" else "Hold for Me",
                checked = on,
                position = pos,
                onChange = { next ->
                    on = next
                    CallAssist.setOn(context, next)
                },
            )
        }
        if (CallAssist.IVR_ENABLED) {
            add { pos ->
                SettingsActionRow(
                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                    title = "Saved menus",
                    trailingText = when (savedMenus) {
                        0 -> "None"
                        1 -> "1"
                        else -> "$savedMenus"
                    },
                    enabled = savedMenus > 0,
                    showChevron = savedMenus > 0,
                    position = pos,
                    onClick = { confirmClear = true },
                )
            }
        }
    }

    SettingsSectionLabel("Call assist")
    SettingsGroup {
        rows.forEachIndexed { idx, row -> row(cardPosition(idx, rows.size)) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear saved menus?") },
            text = {
                Text(
                    "Saved phone menu shortcuts for $savedMenus ${if (savedMenus == 1) "business" else "businesses"} will be cleared. They'll be learned again when you call.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    haptics.play(SettingsHaptic.Tap)
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { IvrCache(context).clear() }
                        savedMenus = 0
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Keep") } },
        )
    }
}

/** Whether a saved call is written out, summed up, or announced automatically after hanging up. */
@Composable
private fun AfterCallSection(
    notifySaved: Boolean,
    onNotifySavedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var write by remember { mutableStateOf(Auto.transcribe(context)) }
    var sum by remember { mutableStateOf(Auto.summarize(context)) }

    SettingsSectionLabel("After calls")
    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Rounded.Description,
            title = "Auto-transcribe",
            checked = write,
            position = CardPosition.TOP,
            onChange = {
                write = it
                Auto.setTranscribe(context, it)
            },
        )
        SettingsSwitchRow(
            icon = Icons.Rounded.AutoAwesome,
            title = "Auto-summarize",
            checked = sum,
            position = CardPosition.MIDDLE,
            onChange = {
                sum = it
                Auto.setSummarize(context, it)
            },
        )
        SettingsSwitchRow(
            icon = Icons.Rounded.Notifications,
            title = "Notify when saved",
            checked = notifySaved,
            position = CardPosition.BOTTOM,
            onChange = onNotifySavedChange,
        )
    }
}

@Composable
private fun MoreSection(
    storage: Recordings.StorageStats?,
    retention: Retention,
    expandedKey: String?,
    onToggleExpand: (String) -> Unit,
    onSelectRetention: (Retention) -> Unit,
    onOpenCleanUp: () -> Unit,
    modelIn: Boolean,
    onRemoveModel: () -> Unit,
    onBack: () -> Unit,
    open: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val hasRecordings = (storage?.count ?: 0) > 0
    val rows = buildList<@Composable (CardPosition) -> Unit> {
        add { pos ->
            SettingsInfoRow(
                icon = Icons.Rounded.Storage,
                title = "Storage",
                trailingText = storage?.let { stats ->
                    if (stats.count == 0) "0 MB"
                    else "${CallSearch.formatStorageBytes(stats.bytes)} · ${stats.count}"
                } ?: "…",
                position = pos,
            )
        }
        add { pos ->
            SettingsChoiceRow(
                icon = Icons.Rounded.AutoDelete,
                title = "Auto-delete",
                selected = retention,
                options = Retention.entries,
                valueLabel = { it.label },
                optionLabel = { it.shortLabel },
                expanded = expandedKey == "autoDelete",
                position = pos,
                badgeActive = retention != Retention.Off,
                onToggleExpand = { onToggleExpand("autoDelete") },
                onSelect = onSelectRetention,
            )
        }
        if (hasRecordings) {
            add { pos ->
                SettingsActionRow(
                    icon = Icons.Rounded.DeleteSweep,
                    title = "Clean up",
                    trailingText = "Old calls",
                    position = pos,
                    onClick = onOpenCleanUp,
                )
            }
        }
        if (modelIn) {
            add { pos ->
                SettingsActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = "Clearer model",
                    trailingText = "${IndicModel.SIZE / 1_000_000} MB",
                    position = pos,
                    onClick = onRemoveModel,
                )
            }
        }
        add { pos ->
            SettingsActionRow(
                icon = Icons.Rounded.VerifiedUser,
                title = "Play Protect",
                trailingText = "Settings",
                position = pos,
                onClick = { open(Intent("com.google.android.gms.settings.VERIFY_APPS_SETTINGS")) },
            )
        }
        add { pos ->
            SettingsActionRow(
                icon = Icons.Rounded.Explore,
                title = "Setup guide",
                position = pos,
                onClick = {
                    OnboardingPrefs.reset(context)
                    onBack()
                },
            )
        }
        add { pos ->
            SettingsActionRow(
                icon = Icons.Rounded.Code,
                title = "Source code",
                trailingText = "GitHub",
                position = pos,
                onClick = { open(Intent(Intent.ACTION_VIEW, Uri.parse(REPO))) },
            )
        }
    }

    SettingsSectionLabel("More")
    SettingsGroup {
        rows.forEachIndexed { idx, row -> row(cardPosition(idx, rows.size)) }
    }
}

@Composable
private fun CleanUpDialog(
    onDelete: (List<Recording>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberSettingsHaptics()
    var picked by remember { mutableStateOf(Retention.Month) }
    val all by produceState<List<Recording>?>(null) {
        value = withContext(Dispatchers.IO) { Recordings.list(context) }
    }
    val now = remember { System.currentTimeMillis() }
    val targets = remember(all, picked, now) {
        all?.let { Cleanup.expired(it, picked, now) }.orEmpty()
    }
    val bytes = remember(targets) { Cleanup.totalBytes(targets) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clean up old calls") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Remove recordings older than:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChoiceGroup(
                    options = Retention.cleanupChoices,
                    selected = picked,
                    label = { it.shortLabel },
                    onSelect = { picked = it },
                )
                Spacer(Modifier.height(2.dp))
                val summary = when {
                    all == null -> "Checking recordings…"
                    targets.isEmpty() -> "No recordings older than ${picked.label}."
                    targets.size == 1 -> "1 recording (${CallSearch.formatStorageBytes(bytes)}) will be deleted."
                    else -> "${targets.size} recordings (${CallSearch.formatStorageBytes(bytes)}) will be deleted."
                }
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (targets.isNotEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = targets.isNotEmpty(),
                onClick = {
                    haptics.play(SettingsHaptic.Tap)
                    onDelete(targets)
                },
            ) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun VoicemailRow(
    on: Boolean,
    position: CardPosition = CardPosition.SINGLE,
    onChange: (Boolean) -> Unit,
) {
    SettingsSwitchRow(
        icon = Icons.Rounded.Voicemail,
        title = "Voicemail",
        checked = on,
        position = position,
        onChange = onChange,
    )
}

/** Pure readiness check: Shizuku alone makes call recording ready; otherwise both Microphone and Accessibility are required. */
internal fun isRecordingReady(
    shizukuReady: Boolean,
    micGranted: Boolean,
    accessibilityOn: Boolean,
): Boolean = shizukuReady || (micGranted && accessibilityOn)

/** Whether Tring++ is ready to record calls via Shizuku (preferred) or Microphone + Accessibility fallback. */
fun recordingReady(context: Context): Boolean = isRecordingReady(
    shizukuReady = Shell.status.value == Shell.Status.Ready,
    micGranted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
    accessibilityOn = recorderOn(context),
)

/** whether Tring Recorder is switched on in Accessibility */
fun recorderOn(context: Context): Boolean {
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    val me = ComponentName(context, CallRecorder::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}
