package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Voicemail
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import io.github.jaswantk917.tring.recorder.adb.ShellAutoStarter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The recorder's home: your recorded calls, each with its transcript and a summary, made on the phone. */
class RecordingsActivity : ComponentActivity() {
    private val notes by lazy { Notes(this) }
    private val processor by lazy { Processor.get(this) }
    private var recordings by mutableStateOf<List<Recording>?>(null)
    private var setupDone by mutableStateOf(true)
    private var showOnboarding by mutableStateOf(false)
    private var resumedTick by mutableIntStateOf(0)
    private var update by mutableStateOf<Release?>(null)
    private var open by mutableStateOf<Long?>(null)
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Shell.start(applicationContext)
        if (ShellAutoStarter.isPaired(applicationContext)) {
            ShellAutoStarter.ensureStarted(applicationContext)
        }
        open = savedInstanceState?.getLong(EXTRA_OPEN, -1)?.takeIf { it >= 0 } ?: opened(intent)
        val initialReady = recordingReady()
        setupDone = initialReady
        showOnboarding = open == null && OnboardingPrefs.shouldShow(this, initialReady)
        Updates.schedule(this)
        Cleanup.schedule(this)
        lifecycleScope.launch {
            runCatching { Updates.check(this@RecordingsActivity) }
            update = Updates.available(this@RecordingsActivity)
        }
        setContent {
            val shell by Shell.status.collectAsState()
            val backend by Shell.backend.collectAsState()
            LaunchedEffect(shell, backend, resumedTick) {
                setupDone = recordingReady()
            }
            RecorderTheme {
                if (showOnboarding) {
                    RecorderOnboarding(
                        resumed = resumedTick,
                        onAskPermission = { requestPermissions(arrayOf(it), 9) },
                        onDone = {
                            OnboardingPrefs.markDone(this)
                            showOnboarding = false
                            resumedTick++
                            refresh()
                        },
                    )
                } else {
                    RecorderApp(
                        recordings = recordings,
                        setupDone = setupDone,
                        update = update,
                        open = open,
                        notes = notes,
                        processor = processor,
                        onOpen = { open = it },
                        onSetup = { startActivity(Intent(this, SetupActivity::class.java)) },
                        onUpdate = { runCatching { startActivity(Updates.download(it)) } },
                        onShare = ::share,
                        onShareText = ::shareText,
                        onDelete = ::delete,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened(intent)?.let {
            open = it
            showOnboarding = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        open?.let { outState.putLong(EXTRA_OPEN, it) }
    }

    override fun onResume() {
        super.onResume()
        Shell.refresh()
        if (ShellAutoStarter.isPaired(applicationContext)) {
            ShellAutoStarter.ensureStarted(applicationContext)
        }
        resumedTick++
        if (!OnboardingPrefs.isDone(this) && open == null) {
            showOnboarding = true
        }
        // Only ask for Contacts in the background after onboarding is finished
        if (!showOnboarding) {
            val asked = getSharedPreferences("asked", MODE_PRIVATE)
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED && !asked.getBoolean("contacts", false)) {
                asked.edit().putBoolean("contacts", true).apply()
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 7)
            }
        }
        update = Updates.available(this)
        refresh()
    }

    @Deprecated("Deprecated in ComponentActivity")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        resumedTick++
        refresh()
    }

    private fun opened(intent: Intent?) = intent?.getLongExtra(EXTRA_OPEN, -1)?.takeIf { it >= 0 }

    private fun refresh() {
        setupDone = recordingReady()
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                Cleanup.runAuto(this@RecordingsActivity)
                Recordings.list(this@RecordingsActivity)
            }
            recordings = found
            processor.catchUp(found)
        }
    }

    private fun share(recording: Recording) {
        val send = Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, recording.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, recording.who))
    }

    private fun shareText(recording: Recording, text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, recording.who)
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, recording.who))
    }

    private fun delete(recording: Recording) {
        notes.forget(recording.id)
        Callers.forget(this, recording.id)
        UiPrefs.markPlayed(this, recording.id)
        try {
            contentResolver.delete(recording.uri, null, null)
            refresh()
        } catch (e: SecurityException) {
            // one saved before a reinstall isn't this install's to delete: Android asks the person
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ask = MediaStore.createDeleteRequest(contentResolver, listOf(recording.uri))
                deleteRequest.launch(IntentSenderRequest.Builder(ask.intentSender).build())
            }
        }
    }

    companion object {
        /** the MediaStore id of a recording to open straight away, from the "Call recorded" note */
        const val EXTRA_OPEN = "open"
    }
}

@Composable
fun RecorderTheme(
    paletteOverride: RecorderPalette? = null,
    darkModeOverride: DarkMode? = null,
    fontOverride: AppFont? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    if (!inspecting) remember(context) { UiPrefs.ensureLoaded(context) }
    val prefDarkMode by UiPrefs.darkMode.collectAsState()
    val prefPalette by UiPrefs.palette.collectAsState()
    val prefFont by UiPrefs.font.collectAsState()
    val amoled by UiPrefs.amoled.collectAsState()
    val blur by UiPrefs.blur.collectAsState()

    val darkMode = darkModeOverride ?: prefDarkMode
    val palette = paletteOverride ?: prefPalette
    val font = fontOverride ?: prefFont
    val dark = darkMode.isDark()
    val base = palette.colorScheme(context, dark)
    val trueBlack = dark && amoled && !inspecting
    val scheme = if (trueBlack) with(SuitePalettes) { base.toAmoled() } else base

    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            val activity = view.context as? android.app.Activity ?: return@SideEffect
            val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        LocalDarkTheme provides dark,
        LocalAmoled provides trueBlack,
        LocalBlur provides blur,
        androidx.compose.material3.LocalTonalElevationEnabled provides !trueBlack,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            typography = recorderTypography(font),
            content = content,
        )
    }
}

@Composable
fun RecorderApp(
    recordings: List<Recording>?,
    setupDone: Boolean,
    update: Release?,
    open: Long?,
    notes: Notes,
    processor: Processor,
    onOpen: (Long?) -> Unit,
    onSetup: () -> Unit,
    onUpdate: (Release) -> Unit,
    onShare: (Recording) -> Unit,
    onDelete: (Recording) -> Unit,
    onShareText: (Recording, String) -> Unit = { _, _ -> },
) {
    val motion = MaterialTheme.motionScheme
    val current = recordings?.firstOrNull { it.id == open }
    BackHandler(current != null) { onOpen(null) }
    // a Surface, not a background: it is what gives text and icons their on-surface colour
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(
            current,
            contentKey = { it?.id },
            // a full-screen move: Material's slow spatial spring for the slide, the effects springs for the fades
            transitionSpec = {
                if (targetState != null) (slideInHorizontally(motion.slowSpatialSpec()) { it / 3 } + fadeIn(motion.defaultEffectsSpec())) togetherWith (slideOutHorizontally(motion.slowSpatialSpec()) { -it / 6 } + fadeOut(motion.fastEffectsSpec()))
                else (slideInHorizontally(motion.slowSpatialSpec()) { -it / 6 } + fadeIn(motion.defaultEffectsSpec())) togetherWith (slideOutHorizontally(motion.slowSpatialSpec()) { it / 3 } + fadeOut(motion.fastEffectsSpec()))
            },
            modifier = Modifier.fillMaxSize(),
            label = "screen",
        ) { recording ->
            if (recording == null) {
                RecordingList(recordings, setupDone, update, notes, processor, onSetup, onUpdate, onOpen = { onOpen(it.id) })
            } else {
                RecordingDetail(
                    recording = recording,
                    notes = notes,
                    processor = processor,
                    onBack = { onOpen(null) },
                    onShare = { onShare(recording) },
                    onShareText = { text -> onShareText(recording, text) },
                    onDelete = { onOpen(null); onDelete(recording) },
                )
            }
        }
    }
}

@Composable
private fun RecordingList(
    recordings: List<Recording>?,
    setupDone: Boolean,
    update: Release?,
    notes: Notes,
    processor: Processor,
    onSetup: () -> Unit,
    onUpdate: (Release) -> Unit,
    onOpen: (Recording) -> Unit,
) {
    val bars = WindowInsets.systemBars.asPaddingValues()
    val work by processor.work.collectAsState()
    val tick by processor.saved.collectAsState()
    val unplayedIds by UiPrefs.unplayedIds.collectAsState()
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    val shell by Shell.status.collectAsState()
    val liveCall by Screening.live.collectAsState()
    val activeLive = liveCall?.takeIf { it.stage != Screening.Stage.Ended && it.stage != Screening.Stage.Connected }
    val screening = remember(shell, recordings, inspecting) { !inspecting && Screening.isOn(context) && Screening.canRun(context) }
    val density = LocalDensity.current
    var headerHeight by remember { mutableStateOf(120.dp) }
    var titleHeight by remember { mutableFloatStateOf(0f) }
    val searchState = rememberTextFieldState()
    val query = searchState.text.toString()
    var filter by rememberSaveable { mutableStateOf(CallFilter.All) }

    fun loadMeta(list: List<Recording>): Map<Long, CallMeta> = buildMap(list.size) {
        for (rec in list) {
            val summary = notes.summary(rec.id)?.takeIf { it.isNotEmpty() }
            val lines = notes.transcript(rec.id)
            val gist = summary?.lineSequence()?.firstOrNull()?.removePrefix("• ")
                ?: lines?.let(Excerpt::of)?.text
            val transcriptText = lines?.takeIf { it.isNotEmpty() }?.joinToString(" ") { it.text }
            put(
                rec.id,
                CallMeta(
                    isMessage = notes.isMessage(rec.id),
                    isTapTalk = notes.isTapTalk(rec.id),
                    summary = summary,
                    gist = gist,
                    transcriptText = transcriptText,
                ),
            )
        }
    }

    // lightweight IO-backed cache of summaries, transcripts, and message flags for both rows and search
    val initialMeta = remember(recordings, tick, inspecting) {
        if (inspecting) loadMeta(recordings.orEmpty()) else emptyMap()
    }
    val metaById by produceState(initialMeta, recordings, tick) {
        val list = recordings.orEmpty()
        if (list.isEmpty()) {
            value = emptyMap()
            return@produceState
        }
        if (inspecting) {
            value = loadMeta(list)
            return@produceState
        }
        value = withContext(Dispatchers.IO) { loadMeta(list) }
    }

    val filtering = query.isNotBlank() || filter != CallFilter.All
    val filtered = remember(recordings, query, filter, metaById) {
        recordings?.let { CallSearch.filter(it, query, filter, metaById) }
    }
    val grouped = remember(filtered) {
        val groups = ArrayList<Pair<String, MutableList<Recording>>>()
        for (rec in filtered.orEmpty()) {
            val label = dayLabel(rec.at)
            if (groups.isEmpty() || groups.last().first != label) {
                groups += label to mutableListOf(rec)
            } else {
                groups.last().second += rec
            }
        }
        groups
    }

    // scrolling down tucks the title away, scrolling up brings it back, as in Ghanti
    var collapse by remember { mutableFloatStateOf(0f) }
    val collapser = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                collapse = (collapse - available.y).coerceIn(0f, titleHeight)
                return Offset.Zero
            }
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(collapser)) {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .testTag(TAG_RECORDINGS_LIST)
                .edgeBlur(top = { headerHeight - with(density) { collapse.toDp() } }, bottom = bars.calculateBottomPadding() + 24.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = headerHeight + 8.dp, bottom = bars.calculateBottomPadding() + 40.dp),
        ) {
            if (activeLive != null) {
                item(key = "live-call") {
                    LiveCallReturnBanner(
                        live = activeLive,
                        onReturn = { Screening.reopen(context) },
                    )
                }
            }
            if (!recordings.isNullOrEmpty()) {
                item(key = "search-filters") {
                    SearchAndFilters(
                        searchState = searchState,
                        filter = filter,
                        onFilterChange = { filter = it },
                    )
                }
            }
            if (!filtering && update != null) item(key = "update") { UpdateCard(update, onUpdate) }
            if (!filtering && !setupDone) item(key = "setup") { SetupCard(onSetup) }
            if (!filtering && !recordings.isNullOrEmpty()) item(key = "lately") { LatelyCard(recordings, notes, processor, tick, working = work.isNotEmpty()) }
            when {
                recordings == null -> Unit
                recordings.isEmpty() -> item(key = "empty") { Empty() }
                grouped.isEmpty() -> item(key = "empty-search") {
                    EmptySearch(query = query, filter = filter, onClear = { searchState.clearText(); filter = CallFilter.All })
                }
                else -> {
                    grouped.forEach { (label, dayCalls) ->
                        item(key = "day-$label-${dayCalls.first().id}") {
                            Text(
                                label,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 18.dp, bottom = 8.dp, start = 4.dp).animateItem(),
                            )
                        }
                        dayCalls.forEachIndexed { index, recording ->
                            val shape = groupedRowShape(index, dayCalls.size)
                            val rowMeta = metaById[recording.id]
                            val unplayed = !inspecting && recording.id in unplayedIds && (rowMeta?.isMessage == true || rowMeta?.isTapTalk == true)
                            item(key = recording.id) {
                                RecordingRow(
                                    recording = recording,
                                    meta = rowMeta,
                                    unplayed = unplayed,
                                    working = work[recording.id].let { it != null && it !is Processor.Work.Failed },
                                    shape = shape,
                                    onClick = { onOpen(recording) },
                                    modifier = Modifier
                                        .padding(bottom = if (index < dayCalls.lastIndex) 3.dp else 0.dp)
                                        .animateItem(),
                                )
                            }
                        }
                    }
                }
            }
        }
        ListHeader(
            title = "Your calls",
            line = when {
                screening -> "Answering strangers for you"
                recordings.isNullOrEmpty() -> "Kept on this phone, only for you"
                recordings.size == 1 -> "1 call kept on this phone"
                else -> "${recordings.size} calls kept on this phone"
            },
            lineColor = if (screening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            onSettings = onSetup,
            collapse = { collapse },
            onTitleHeight = { titleHeight = it.toFloat() },
            modifier = Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } },
        )
        StatusBarWash()
    }
}

private fun groupedRowShape(index: Int, count: Int): RoundedCornerShape = when {
    count <= 1 -> RoundedCornerShape(24.dp)
    index == 0 -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
    index == count - 1 -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
    else -> RoundedCornerShape(4.dp)
}

@Composable
private fun SearchAndFilters(
    searchState: androidx.compose.foundation.text.input.TextFieldState,
    filter: CallFilter,
    onFilterChange: (CallFilter) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val hasQuery = searchState.text.isNotEmpty()
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Surface(
            color = scheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (!hasQuery) {
                        Text(
                            "Search calls & transcripts",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        state = searchState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth().testTag(TAG_SEARCH_INPUT),
                    )
                }
                AnimatedVisibility(hasQuery, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            searchState.clearText()
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(Icons.Rounded.Close, "Clear search", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CallFilter.entries.forEach { item ->
                FilterChip(
                    selected = filter == item,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onFilterChange(item)
                    },
                    label = { Text(item.label, maxLines = 1, softWrap = false) },
                    shape = CircleShape,
                )
            }
        }
    }
}

@Composable
private fun EmptySearch(query: String, filter: CallFilter, onClear: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    Column(
        Modifier.fillMaxWidth().padding(top = 56.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(80.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.SearchOff, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
        }
        val heading = if (query.isNotBlank()) "No calls match \"${query.trim()}\"" else "No calls match ${filter.label}"
        Text(heading, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 18.dp))
        Text(
            "Try a different name, word from a transcript, or clear your filter.",
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
        )
        FilledTonalButton(onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onClear()
        }) {
            Text("Clear")
        }
    }
}

@Composable
private fun UpdateCard(update: Release, onUpdate: (Release) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainerHigh, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Version ${update.version} is out", style = MaterialTheme.typography.titleMedium)
                val first = update.notes.lineSequence().map { it.trim().removePrefix("- ").removePrefix("* ") }.firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                if (first != null) {
                    Text(first, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = { onUpdate(update) }) { Text("Get it") }
        }
    }
}

@Composable
private fun SetupCard(onSetup: () -> Unit) {
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    val paired = remember(inspecting) { !inspecting && ShellAutoStarter.isPaired(context) }
    val connecting by ShellAutoStarter.isConnecting.collectAsState()
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.tertiaryContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clickable(onClick = onSetup),
    ) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (paired) "Call audio paused" else "One step left",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onTertiaryContainer,
                )
                Text(
                    if (paired) {
                        "Turn on Wi-Fi or toggle Wireless debugging to reconnect."
                    } else {
                        "Calls can't be recorded until this is done."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onTertiaryContainer,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = {
                    if (paired) ShellAutoStarter.tryAutoStartAsync(context) else onSetup()
                },
                enabled = !paired || !connecting,
                colors = ButtonDefaults.buttonColors(containerColor = scheme.tertiary, contentColor = scheme.onTertiary),
            ) {
                Text(
                    when {
                        paired && connecting -> "Connecting…"
                        paired -> "Reconnect"
                        else -> "Finish"
                    },
                )
            }
        }
    }
}

/** what you've been talking about lately: a summary of your recent calls' summaries */
@Composable
private fun LatelyCard(recordings: List<Recording>, notes: Notes, processor: Processor, tick: Int, working: Boolean) {
    val busy by processor.latelyBusy.collectAsState()
    val canSummarize by processor.canSummarize.collectAsState()
    val text = remember(tick) { notes.lately()?.first }
    val summarised = remember(recordings, tick) { processor.summarised(recordings).size }
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    val haptics = LocalHapticFeedback.current
    // folded away stays folded away, the next time the app opens too
    val prefs = remember(inspecting) { if (inspecting) null else context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    // three lines until asked for more, so your calls stay on the first screen
    var open by remember { mutableStateOf(if (inspecting) true else prefs?.getBoolean(LATELY_OPEN, false) == true) }
    val turn by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "fold")
    if (!inspecting && canSummarize == false) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(28.dp), border = amoledCardBorder(), modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 16.dp).animateContentSize()) {
            val color = MaterialTheme.colorScheme.onSurface
            Row(
                Modifier.clip(RoundedCornerShape(16.dp)).clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    open = !open
                    prefs?.edit()?.putBoolean(LATELY_OPEN, open)?.apply()
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Lately", style = MaterialTheme.typography.titleMedium, color = color, modifier = Modifier.weight(1f))
                if (open) RegenerateButton(enabled = !busy && summarised > 0, onClick = { processor.lately(recordings) })
                Icon(
                    Icons.Rounded.ExpandMore, if (open) "Show less" else "Show more", tint = color,
                    modifier = Modifier.padding(12.dp).size(24.dp).rotate(turn),
                )
            }
            val state = when {
                busy -> 0
                text != null -> 1
                working -> 2
                else -> 3
            }
            Crossfade(state, label = "lately") {
                when (it) {
                    0 -> Thinking(if (summarised == 1) "Reading your last call…" else "Reading your last $summarised calls…", color)
                    1 -> Text(
                        text.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 14.dp),
                    )
                    2 -> Thinking("Listening to your recent calls…", color)
                    else -> Text("What you've been talking about shows here once calls are transcribed.", style = MaterialTheme.typography.bodyMedium, color = color.copy(alpha = 0.7f), modifier = Modifier.padding(top = 8.dp, end = 12.dp))
                }
            }
        }
    }
}

/** one call inside its day group: who, what it was about in their words, call kind, and how long */
@Composable
private fun RecordingRow(
    recording: Recording,
    meta: CallMeta?,
    unplayed: Boolean,
    working: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val message = meta?.isMessage == true
    val tapTalk = meta?.isTapTalk == true
    val kind = remember(recording.how, message, tapTalk) { CallSearch.callKindLabel(recording.how, message, tapTalk) }
    val kindIcon = when (kind) {
        "Tap & Talk" -> Icons.Rounded.RecordVoiceOver
        "Message" -> Icons.Rounded.Voicemail
        "Screened" -> Icons.Rounded.Shield
        "You called" -> Icons.AutoMirrored.Rounded.CallMade
        "Picked up" -> Icons.AutoMirrored.Rounded.CallReceived
        else -> null
    }
    Surface(
        color = scheme.surfaceContainerLow,
        shape = shape,
        border = amoledCardBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Avatar(recording.who, 48.dp, contactId = recording.contactId)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            recording.who,
                            style = if (unplayed) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (tapTalk) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Tap & Talk",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onPrimaryContainer,
                                maxLines = 1,
                                modifier = Modifier.clip(CircleShape).background(scheme.primaryContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        } else if (message) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Message",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onTertiaryContainer,
                                maxLines = 1,
                                modifier = Modifier.clip(CircleShape).background(scheme.tertiaryContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Crossfade(working, label = "row") { busy ->
                        if (busy) {
                            LoadingIndicator(Modifier.size(20.dp))
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (unplayed) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(scheme.primary),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    timeLabel(recording.at),
                                    style = if (unplayed) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
                                    color = if (unplayed) scheme.primary else scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                meta?.gist?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
                Row(
                    Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (kindIcon != null) {
                        Icon(
                            kindIcon,
                            contentDescription = null,
                            tint = when {
                                tapTalk -> scheme.primary
                                message -> scheme.tertiary
                                else -> scheme.outline
                            },
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        listOfNotNull(kind, spokenLength(recording.durationMs)).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun Empty() {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(scheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.GraphicEq, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(44.dp))
        }
        Text("Your calls will land here", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 20.dp))
        Text(
            "Tap Record during a call in Tring, or let it record calls by itself.",
            style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp, start = 32.dp, end = 32.dp),
        )
    }
}

@Composable
private fun RecordingDetail(
    recording: Recording,
    notes: Notes,
    processor: Processor,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onShareText: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val tick by processor.saved.collectAsState()
    val all by processor.work.collectAsState()
    val canSummarize by processor.canSummarize.collectAsState()
    val work = all[recording.id]
    val lines = remember(recording.id, tick) { notes.transcript(recording.id) }
    val summary = remember(recording.id, tick) { notes.summary(recording.id)?.let { Summarizer.tidy(it, recording.durationMs) } }
    val clearer = remember(recording.id, tick) { notes.clearer(recording.id) }
    val model by IndicModel.state.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    var shareMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    val supported = inspecting || Shruti.available
    val playback = rememberPlayback(recording, preview = inspecting)
    val haptics = LocalHapticFeedback.current
    val fits = remember(inspecting) { !inspecting && IndicModel.runsHere(context) }

    LaunchedEffect(recording.id, inspecting) {
        if (inspecting) return@LaunchedEffect
        UiPrefs.markPlayed(context, recording.id)
        IndicModel.refresh(context)
        when {
            work != null -> Unit
            lines == null && supported && Auto.transcribe(context) -> processor.transcribe(recording)
            !lines.isNullOrEmpty() && summary == null && Auto.summarize(context) -> processor.summarize(recording)
        }
    }
    LaunchedEffect(playback.playing, inspecting) {
        if (!inspecting && playback.playing) {
            UiPrefs.markPlayed(context, recording.id)
        }
    }

    val bars = WindowInsets.systemBars.asPaddingValues()
    val listening = work as? Processor.Work.Listening
    val shown = listening?.lines ?: lines.orEmpty()
    val hasChatSides = remember(shown, listening) { listening == null && shown.any { it.them != null } }
    val minutes = remember(shown) { Minute.of(shown) }
    val list = rememberLazyListState()
    val turns = remember(recording.id, tick) { notes.turns(recording.id) }
    val message = remember(recording.id, tick) { notes.isMessage(recording.id) }
    val tapTalk = remember(recording.id, tick) { notes.isTapTalk(recording.id) }
    val callerNumber = remember(recording.id, recording.number, recording.who, inspecting) {
        recording.number ?: if (inspecting) recording.who.takeIf(Callers::isNumber) else Callers.number(context, recording.id, recording.who)
    }
    val kindDetailLabel = when {
        tapTalk -> "Tap & Talk"
        message -> "Left a message"
        else -> recording.how
    }
    // the bar only lifts off the page once the page has moved under it
    val lifted by animateFloatAsState(if (list.canScrollBackward) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "bar")
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(64.dp) }
    val surface = MaterialTheme.colorScheme.surface
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().edgeBlur(top = { barHeight }, bottom = bars.calculateBottomPadding() + 24.dp),
            state = list,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = barHeight + 4.dp, bottom = bars.calculateBottomPadding() + 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "title") {
                // someone in your contacts: their card in Tring
                val card = recording.contactId?.let { id ->
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            openCard(context, id)
                        }
                        .padding(vertical = 4.dp, horizontal = 4.dp)
                } ?: Modifier.fillMaxWidth()
                Row(card, verticalAlignment = Alignment.CenterVertically) {
                    Avatar(recording.who, 64.dp, contactId = recording.contactId)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(recording.who, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(kindDetailLabel, "${dayLabel(recording.at)}, ${timeLabel(recording.at)}").joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (recording.contactId != null) {
                        Spacer(Modifier.width(8.dp))
                        Row(
                            Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Card", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (callerNumber != null) {
                item(key = "quick-actions") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                dialNumber(context, callerNumber)
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Call back", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                smsNumber(context, callerNumber)
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Rounded.Sms, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("SMS", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            item(key = "player") { Player(playback, turns) }
            if (canSummarize != false || summary != null) {
                item(key = "summary") {
                    SummaryCard(
                        summary = summary,
                        working = work == Processor.Work.Summarizing,
                        waiting = lines == null,
                        canRegenerate = !lines.isNullOrEmpty() && work == null,
                        onRegenerate = { processor.summarize(recording) },
                    )
                }
            }
            item(key = "transcript-head") {
                Column(Modifier.padding(top = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("What was said", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        if (listening == null && shown.isNotEmpty()) CopyButton { Minute.plain(shown) }
                        RegenerateButton(enabled = listening == null && supported, onClick = { processor.transcribe(recording) })
                    }
                    if (shown.any { it.unsure }) {
                        Text(
                            "Faded words were hard to make out, so they may be wrong.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 8.dp, bottom = 4.dp),
                        )
                    }
                }
            }
            item(key = "transcript-state") {
                Column(Modifier.animateContentSize()) {
                    if (supported && fits) {
                        ClearerOffer(
                            model, written = clearer, busy = work != null, onMobileData = rememberOnMobileData(),
                            onDownload = { IndicModel.download(context) }, onCancel = IndicModel::cancel, onWrite = { processor.clearer(recording) },
                        )
                    }
                    listening?.let { TranscribeProgress(it.progress, onStop = if (it.clearer) processor::stopClearer else null) }
                    (work as? Processor.Work.Failed)?.let { Text(it.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
                    if (!supported) {
                        Text("Transcripts need a phone with a 64-bit ARM processor.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    } else if (work == null && lines?.isEmpty() == true) {
                        Text("No words were made out in this call.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    }
                }
            }
            if (hasChatSides) {
                itemsIndexed(shown, key = { idx, line -> "chat-$idx-${line.atMs}" }) { index, line ->
                    val nextAt = shown.getOrNull(index + 1)?.atMs ?: Int.MAX_VALUE
                    val active = playback.playing && playback.position >= line.atMs && playback.position < nextAt
                    TapTalkTranscriptBubble(
                        line = line,
                        active = active,
                        canSeek = playback.prepared,
                        onSeek = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            playback.seekTo(line.atMs, startPlaying = true)
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            } else {
                items(minutes, key = { "minute-${it.index}" }) { minute ->
                    val active = playback.playing && playback.position >= minute.atMs && playback.position < minute.atMs + 60_000
                    SpokenMinute(
                        minute = minute,
                        active = active,
                        canSeek = playback.prepared,
                        onSeek = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            playback.seekTo(minute.atMs, startPlaying = true)
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
        // Ghanti's see-through bar: the page slides under it into the blur; the name shows once the big one has gone under
        Row(
            Modifier.fillMaxWidth()
                .onSizeChanged { barHeight = with(density) { it.height.toDp() } }
                .drawBehind {
                    drawRect(Brush.verticalGradient(0f to surface.copy(alpha = 0.85f), 0.65f to surface.copy(alpha = 0.65f + 0.2f * lifted), 1f to surface.copy(alpha = 0.45f * lifted)))
                }
                .padding(top = bars.calculateTopPadding())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(
                recording.who, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).alpha(lifted),
            )
            Box {
                IconButton(onClick = { shareMenu = true }) { Icon(Icons.Rounded.Share, "Share") }
                DropdownMenu(
                    expanded = shareMenu,
                    onDismissRequest = { shareMenu = false },
                    shape = RoundedCornerShape(20.dp),
                ) {
                    DropdownMenuItem(
                        text = { Text("Share audio (.m4a)") },
                        leadingIcon = { Icon(Icons.Rounded.AudioFile, null) },
                        onClick = {
                            shareMenu = false
                            onShare()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Share summary & transcript") },
                        leadingIcon = { Icon(Icons.Rounded.Description, null) },
                        enabled = !summary.isNullOrEmpty() || shown.isNotEmpty(),
                        onClick = {
                            shareMenu = false
                            onShareText(CallSearch.formatShareText(recording.who, recording.at, recording.durationMs, summary, shown))
                        },
                    )
                }
            }
            IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Rounded.Delete, "Delete") }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this recording?") },
            text = { Text("The recording, its transcript and its summary go for good.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

/** a call's player, held by the page: async prepared, audio-focus aware, and paused automatically in the background */
private class Playback(context: Context, recording: Recording, preview: Boolean = false) {
    private val audioManager = if (preview) null else context.applicationContext.getSystemService(AudioManager::class.java)
    private val mainHandler = if (preview) null else Handler(Looper.getMainLooper())
    private val audioAttributes = if (preview) null else AudioAttributes.Builder()
        .setUsage(AudioManager.STREAM_MUSIC.let { AudioAttributes.USAGE_MEDIA })
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest: AudioFocusRequest? = if (preview) null else AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(audioAttributes!!)
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener({ change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            ) {
                pause()
            }
        }, mainHandler!!)
        .build()

    @Volatile private var released = false
    private var hasFocus = false
    var player: MediaPlayer? = null
        private set

    var loading by mutableStateOf(!preview)
        private set
    var prepared by mutableStateOf(preview)
        private set
    var playing by mutableStateOf(false)
        private set
    var position by mutableIntStateOf(if (preview) (recording.durationMs / 4).toInt() else 0)
    var length by mutableIntStateOf(recording.durationMs.toInt().coerceAtLeast(1))
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    private var appliedSpeed = 1f

    init {
        if (!preview) {
            val mp = runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(audioAttributes!!)
                    setOnPreparedListener { readyPlayer ->
                        if (released) return@setOnPreparedListener
                        length = readyPlayer.duration.coerceAtLeast(1)
                        prepared = true
                        loading = false
                    }
                    setOnCompletionListener {
                        if (released) return@setOnCompletionListener
                        playing = false
                        position = 0
                        abandonFocus()
                    }
                    setOnErrorListener { _, _, _ ->
                        if (!released) {
                            playing = false
                            prepared = false
                            loading = false
                            abandonFocus()
                        }
                        true
                    }
                    setDataSource(context, recording.uri)
                    prepareAsync()
                }
            }.getOrNull()
            if (mp != null) {
                player = mp
            } else {
                loading = false
                prepared = false
            }
        }
    }

    fun togglePlay(): Boolean {
        return if (playing) {
            pause()
            false
        } else {
            play()
            playing
        }
    }

    fun play() {
        val p = player ?: return
        if (released || !prepared || playing) return
        val req = focusRequest ?: return
        val granted = audioManager?.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) return
        hasFocus = true
        runCatching {
            p.start()
            if (appliedSpeed != speed) {
                p.playbackParams = p.playbackParams.setSpeed(speed)
                appliedSpeed = speed
            }
            playing = true
        }.onFailure {
            playing = false
            abandonFocus()
        }
    }

    fun pause() {
        val p = player
        if (p != null && !released && playing) {
            runCatching { if (p.isPlaying) p.pause() }
        }
        playing = false
        abandonFocus()
    }

    fun seekTo(targetMs: Int, startPlaying: Boolean = false) {
        val p = player ?: return
        if (released || !prepared) return
        val clamped = targetMs.coerceIn(0, length)
        position = clamped
        runCatching { p.seekTo(clamped) }
        if (startPlaying && !playing) play()
    }

    fun skipBy(deltaMs: Int) = seekTo(position + deltaMs)

    fun cycleSpeed() {
        val next = CallSearch.nextSpeed(speed)
        speed = next
        val p = player ?: return
        // only update playbackParams while actively playing; setting it while paused can auto-start MediaPlayer
        if (!released && prepared && playing) {
            runCatching {
                p.playbackParams = p.playbackParams.setSpeed(next)
                appliedSpeed = next
            }
        }
    }

    fun pollPosition() {
        val p = player ?: return
        if (!released && prepared && playing) {
            runCatching { position = p.currentPosition.coerceIn(0, length) }
        }
    }

    fun release() {
        if (released) return
        released = true
        playing = false
        prepared = false
        loading = false
        abandonFocus()
        runCatching { player?.release() }
        player = null
    }

    private fun abandonFocus() {
        if (hasFocus) {
            hasFocus = false
            focusRequest?.let { req -> runCatching { audioManager?.abandonAudioFocusRequest(req) } }
        }
    }
}

@Composable
private fun rememberPlayback(recording: Recording, preview: Boolean = false): Playback {
    val context = LocalContext.current
    val playback = remember(recording.id, preview) { Playback(context, recording, preview) }
    if (!preview) {
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
            playback.pause()
        }
        DisposableEffect(playback) {
            onDispose { playback.release() }
        }
        LaunchedEffect(playback, playback.playing) {
            while (playback.playing && playback.prepared) {
                playback.pollPosition()
                delay(50)
            }
        }
    }
    return playback
}

@Composable
private fun Player(playback: Playback, turns: List<Turn>?) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val scrubSeen by UiPrefs.timelineScrubSeen.collectAsState()
    val playing = playback.playing
    val ready = playback.prepared
    val position = playback.position
    val length = playback.length
    // the button rounds into a circle while it plays and settles back into a soft square at rest
    val corner by animateIntAsState(if (playing) 50 else 30, MaterialTheme.motionScheme.fastSpatialSpec(), label = "shape")
    Surface(color = scheme.surfaceContainer, shape = RoundedCornerShape(32.dp), border = amoledCardBorder(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, end = 18.dp, top = 14.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(
                    onClick = {
                        val nowPlaying = playback.togglePlay()
                        haptics.performHapticFeedback(if (nowPlaying) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    },
                    enabled = ready,
                    shape = RoundedCornerShape(corner),
                    colors = IconButtonDefaults.filledIconButtonColors(),
                    modifier = Modifier.size(64.dp),
                ) {
                    if (playback.loading) {
                        LoadingIndicator(Modifier.size(28.dp))
                    } else {
                        Crossfade(playing, label = "icon") {
                            Icon(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (it) "Pause" else "Play", modifier = Modifier.size(32.dp))
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    VoiceTimeline(
                        turns, length, position, enabled = ready,
                        onSeek = { to -> playback.seekTo(to) },
                        showScrubHint = !scrubSeen,
                        onUserScrub = { UiPrefs.markTimelineScrubSeen(context) },
                    )
                    Row {
                        Text(durationLabel(position.toLong()), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        Text(durationLabel(length.toLong()), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        playback.skipBy(-10_000)
                    },
                    enabled = ready,
                ) {
                    Icon(Icons.Rounded.Replay10, "Rewind 10 seconds")
                }
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        playback.skipBy(10_000)
                    },
                    enabled = ready,
                ) {
                    Icon(Icons.Rounded.Forward10, "Forward 10 seconds")
                }
                Spacer(Modifier.weight(1f))
                Surface(
                    color = if (ready) scheme.secondaryContainer else scheme.surfaceContainerHigh,
                    shape = CircleShape,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = ready) {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            playback.cycleSpeed()
                        },
                ) {
                    Text(
                        CallSearch.speedLabel(playback.speed),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (ready) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(summary: String?, working: Boolean, waiting: Boolean, canRegenerate: Boolean, onRegenerate: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface
    var whole by rememberSaveable { mutableStateOf(false) }
    var clipped by remember(summary) { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(28.dp), border = amoledCardBorder(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 14.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("In short", style = MaterialTheme.typography.titleMedium, color = color, modifier = Modifier.weight(1f))
                if (!working && !summary.isNullOrEmpty()) {
                    CopyButton(label = "Copy summary", clipLabel = "Call summary") { summary }
                }
                RegenerateButton(enabled = canRegenerate, onClick = onRegenerate)
            }
            Crossfade(Triple(working, summary, waiting), label = "summary") { (busy, text, early) ->
                val quiet = color.copy(alpha = 0.7f)
                val inset = Modifier.padding(end = 14.dp)
                when {
                    busy -> Thinking("Summarising on this phone…", color)
                    text == "" -> Text("Too short to tell what it was about.", style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = inset)
                    text != null -> Column {
                        Text(
                            text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (whole) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis, modifier = inset,
                            onTextLayout = { if (!whole) clipped = it.hasVisualOverflow },
                        )
                        if (clipped || whole) {
                            Text(
                                if (whole) "Show less" else "Show all", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(12.dp)).clickable { whole = !whole }.padding(vertical = 12.dp, horizontal = 2.dp),
                            )
                        }
                    }
                    early -> Text("Comes once the transcript is ready.", style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = inset)
                    else -> Text("Tap ↻ to summarise.", style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = inset)
                }
            }
        }
    }
}

/** text to the clipboard, marked private so the phone doesn't preview a call on screen */
@Composable
private fun CopyButton(
    label: String = "Copy the transcript",
    clipLabel: String = "Call transcript",
    text: () -> String,
) {
    val motion = MaterialTheme.motionScheme
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_600)
            copied = false
        }
    }
    IconButton(onClick = {
        val clip = ClipData.newPlainText(clipLabel, text())
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        copied = true
    }) {
        AnimatedContent(copied, transitionSpec = { (fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec())) togetherWith (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec())) }, label = "copy") {
            Icon(if (it) Icons.Rounded.Check else Icons.Rounded.ContentCopy, if (it) "Copied" else label)
        }
    }
}

@Composable
private fun RegenerateButton(enabled: Boolean, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    IconButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onClick() }, enabled = enabled) {
        Icon(Icons.Rounded.Refresh, "Regenerate")
    }
}

@Composable
private fun Thinking(label: String, color: Color) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(32.dp), color = color)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** [onStop]: the clearer model is the one listening, in its own process, and can be stopped */
@Composable
private fun TranscribeProgress(progress: Transcriber.Progress, onStop: (() -> Unit)?) {
    val haptics = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        val fraction by animateFloatAsState(if (progress.of == 0) 0f else progress.done.toFloat() / progress.of, label = "listening")
        if (progress.of == 0) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        else LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.padding(top = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            val who = if (onStop != null) "Writing a clearer transcript" else "Listening on this phone"
            Text(
                if (progress.of == 0) "$who…" else "$who · ${progress.done} of ${progress.of}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            if (onStop != null) {
                TextButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onStop() }) { Text("Stop") }
            }
        }
    }
}

/** The clearer model stays one quiet line until you ask about it, or while it's working. */
@Composable
private fun ClearerOffer(
    state: IndicModel.State,
    written: Boolean,
    busy: Boolean,
    onMobileData: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onWrite: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val underway = state is IndicModel.State.Downloading || state == IndicModel.State.Checking || state is IndicModel.State.Failed
    if (asked || underway || written || busy) {
        ClearerCard(state, written, busy, onMobileData, onDownload, onCancel, onWrite)
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                .clickable { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); asked = true }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Make this transcript clearer", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * The clearer transcript, offered beside the built-in one: the model's download while it isn't in,
 * then a button to write this call again with it, and once it has, a quiet line saying so.
 */
@Composable
internal fun ClearerCard(
    state: IndicModel.State,
    written: Boolean,
    busy: Boolean,
    onMobileData: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onWrite: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    var downloading by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state is IndicModel.State.Downloading || state == IndicModel.State.Checking) downloading = true
        // the one big moment here: a long download landed
        if (state == IndicModel.State.Ready && downloading) {
            downloading = false
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        }
    }
    val scheme = MaterialTheme.colorScheme
    val stage = when {
        state != IndicModel.State.Ready -> "model"
        busy -> "busy"
        written -> "written"
        else -> "offer"
    }
    AnimatedContent(stage, transitionSpec = { (fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec())) togetherWith (fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec())) }, label = "clearer") { now ->
        when (now) {
            "busy" -> Spacer(Modifier.fillMaxWidth())
            "written" -> Row(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Written by the clearer model", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            else -> Surface(color = scheme.tertiaryContainer, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                val color = scheme.onTertiaryContainer
                Column(Modifier.padding(20.dp).animateContentSize()) {
                    Text("Clearer transcript", style = MaterialTheme.typography.titleMedium, color = color)
                    when (state) {
                        IndicModel.State.Ready -> {
                            Text(
                                "Hear this call again with AI4Bharat's Hindi model, which makes out calls far better. It can take a few minutes, with a note and a Stop while it works.",
                                style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(top = 4.dp),
                            )
                            Button(
                                onClick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onWrite() },
                                colors = ButtonDefaults.buttonColors(containerColor = scheme.tertiary, contentColor = scheme.onTertiary),
                                modifier = Modifier.padding(top = 12.dp),
                            ) { Text("Write it") }
                        }
                        is IndicModel.State.Downloading -> {
                            val fraction by animateFloatAsState(state.done.toFloat() / IndicModel.SIZE, label = "download")
                            LinearWavyProgressIndicator(
                                progress = { fraction }, color = color, trackColor = color.copy(alpha = 0.24f),
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            )
                            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${state.done / 1_000_000} of ${IndicModel.SIZE / 1_000_000} MB",
                                    style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onCancel() },
                                    colors = ButtonDefaults.textButtonColors(contentColor = color),
                                ) { Text("Cancel") }
                            }
                        }
                        IndicModel.State.Checking -> {
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), color = color, trackColor = color.copy(alpha = 0.24f))
                            Text("Checking it arrived whole, then unpacking…", style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(top = 8.dp))
                        }
                        IndicModel.State.Missing, is IndicModel.State.Failed -> {
                            Text(
                                "AI4Bharat's Hindi model makes out calls far better than the built-in one. It's a ${IndicModel.SIZE / 1_000_000} MB download, once, and needs ${"%.1f".format(2 * IndicModel.SIZE / 1e9)} GB free while it unpacks. After that it works offline, on the calls you choose.",
                                style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(top = 4.dp),
                            )
                            AnimatedVisibility(onMobileData) {
                                Text(
                                    "You're on mobile data, and this would use ${IndicModel.SIZE / 1_000_000} MB of it.",
                                    style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            if (state is IndicModel.State.Failed) {
                                Row(Modifier.padding(top = 8.dp)) {
                                    Icon(Icons.Rounded.ErrorOutline, null, tint = color, modifier = Modifier.padding(top = 2.dp).size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(state.message, style = MaterialTheme.typography.bodyMedium, color = color)
                                }
                            }
                            Button(
                                onClick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onDownload() },
                                colors = ButtonDefaults.buttonColors(containerColor = scheme.tertiary, contentColor = scheme.onTertiary),
                                modifier = Modifier.padding(top = 12.dp),
                            ) {
                                Text(
                                    when {
                                        onMobileData -> "Download anyway"
                                        state is IndicModel.State.Failed -> "Try again"
                                        else -> "Download"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** follows the connection, so turning Wi-Fi on while the card is up changes what it says */
@Composable
private fun rememberOnMobileData(): Boolean {
    val manager = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    var metered by remember { mutableStateOf(manager.isActiveNetworkMetered) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    return metered
}

/** a minute of the call as one paragraph, with a tappable timestamp pill that seeks the player and highlights while playing */
@Composable
private fun SpokenMinute(
    minute: Minute,
    active: Boolean,
    canSeek: Boolean,
    onSeek: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val faded = scheme.onSurface.copy(alpha = 0.45f)
    val rowTint by animateColorAsState(
        if (active) scheme.primaryContainer.copy(alpha = 0.28f) else Color.Transparent,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "minute-tint",
    )
    val pillBg by animateColorAsState(
        if (active) scheme.primary else scheme.surfaceContainerHigh,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "pill-bg",
    )
    val pillInk by animateColorAsState(
        if (active) scheme.onPrimary else scheme.primary,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "pill-ink",
    )
    val paragraph = remember(minute, faded) {
        buildAnnotatedString {
            minute.lines.forEachIndexed { i, line ->
                if (i > 0) append(' ')
                if (line.unsure) withStyle(SpanStyle(color = faded)) { append(line.text) } else append(line.text)
            }
        }
    }
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(rowTint)
            .animateContentSize()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 1.dp, end = 10.dp)
                .widthIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(pillBg)
                .clickable(enabled = canSeek, onClick = onSeek)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                durationLabel(minute.atMs.toLong()),
                style = MaterialTheme.typography.labelMedium,
                color = pillInk,
                maxLines = 1,
                softWrap = false,
            )
        }
        SelectionContainer(Modifier.weight(1f)) {
            Text(paragraph, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
        }
    }
}

/** 2-sided chat bubble for interactive Tap & Talk transcripts: caller on the left, your spoken replies on the right. */
@Composable
private fun TapTalkTranscriptBubble(
    line: Line,
    active: Boolean,
    canSeek: Boolean,
    onSeek: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val isYou = line.them == false
    val bubbleShape = if (isYou) {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)
    }
    val bubbleBg by animateColorAsState(
        when {
            isYou -> scheme.primaryContainer
            active -> scheme.secondaryContainer
            else -> scheme.surfaceContainerHigh
        },
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "chat-bg",
    )
    val textColor = when {
        isYou -> scheme.onPrimaryContainer
        active -> scheme.onSecondaryContainer
        else -> scheme.onSurface
    }
    val metaColor = textColor.copy(alpha = 0.72f)
    val borderColor = when {
        active -> scheme.primary
        !isYou && LocalAmoled.current -> scheme.outlineVariant.copy(alpha = 0.25f)
        else -> null
    }
    val displayText = remember(line) { line.bubbleText }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (isYou) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier
                .widthIn(max = 310.dp)
                .clip(bubbleShape)
                .background(bubbleBg)
                .then(if (borderColor != null) Modifier.border(1.dp, borderColor, bubbleShape) else Modifier)
                .padding(horizontal = 15.dp, vertical = 11.dp),
        ) {
            SelectionContainer {
                Text(
                    displayText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (line.unsure) textColor.copy(alpha = 0.55f) else textColor,
                )
            }
            Row(
                Modifier
                    .padding(top = 5.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = canSeek, onClick = onSeek)
                    .padding(horizontal = 2.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isYou) {
                    Text("You", style = MaterialTheme.typography.labelSmallEmphasized, color = metaColor, maxLines = 1)
                    Text("·", style = MaterialTheme.typography.labelSmall, color = metaColor)
                }
                Text(
                    durationLabel(line.atMs.toLong()),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) scheme.primary else metaColor,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun dayLabel(at: Long): String {
    val day = Calendar.getInstance().apply { timeInMillis = at }
    val today = Calendar.getInstance()
    fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        same(day, today) -> "Today"
        same(day, yesterday) -> "Yesterday"
        else -> SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(Date(at))
    }
}

private fun timeLabel(at: Long): String = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(at))

private fun durationLabel(ms: Long): String {
    val seconds = ms / 1_000
    return if (seconds >= 3_600) "%d:%02d:%02d".format(seconds / 3_600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

/** "2 min", the way you'd say how long a call was */
private fun spokenLength(ms: Long): String {
    val seconds = ms / 1_000
    return when {
        seconds < 60 -> "$seconds sec"
        seconds < 3_600 -> "${(seconds + 30) / 60} min"
        else -> "${seconds / 3_600} hr ${seconds / 60 % 60} min"
    }
}

private const val LATELY_OPEN = "lately_full"
internal const val TAG_RECORDINGS_LIST = "recordings-list"
internal const val TAG_SEARCH_INPUT = "search-input"

@Composable
private fun LiveCallReturnBanner(
    live: Screening.Live,
    onReturn: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val stageLabel = when (live.stage) {
        Screening.Stage.Meeting -> "Tap & Talk live"
        Screening.Stage.Message -> "Taking a message"
        else -> "Call screening live"
    }
    Surface(
        onClick = onReturn,
        shape = RoundedCornerShape(22.dp),
        color = scheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier.size(36.dp).clip(CircleShape).background(scheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "$stageLabel · ${live.who}",
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Tap to return to the live call",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onPrimaryContainer.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = "Return",
                tint = scheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** someone's card in Tring, from one of their recordings */
private fun openCard(context: Context, contactId: Long) {
    val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
    for (tring in listOf("io.github.jaswantk917.chitthighanti", "io.github.jaswantk917.chitthighanti.debug")) {
        val open = Intent(Intent.ACTION_VIEW, uri).setClassName(tring, "io.github.jaswantk917.ghanti.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(open) }.isSuccess) return
    }
}

/** Opens the phone dialer pre-filled with [number] (no CALL_PHONE permission required). */
private fun dialNumber(context: Context, number: String) {
    val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number.trim(), null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** Opens the default SMS composer addressed to [number]. */
private fun smsNumber(context: Context, number: String) {
    val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number.trim(), null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
