package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Shop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import io.github.jaswantk917.tring.recorder.adb.AdbPairingService
import io.github.jaswantk917.tring.recorder.adb.PairingUiState
import io.github.jaswantk917.tring.recorder.adb.ShellAutoStarter
import kotlinx.coroutines.delay

private val onboardingShapes = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny,
    MaterialShapes.Flower, MaterialShapes.SoftBurst, MaterialShapes.Cookie6Sided,
)

private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

/** Live snapshot of Tring++ setup progress, passed in or derived from the current Context. */
data class RecorderOnboardingState(
    val tringInstalled: Boolean,
    val micGranted: Boolean,
    val notificationsGranted: Boolean,
    val contactsGranted: Boolean,
    val shizukuInstalled: Boolean,
    val shizukuStatus: Shell.Status,
    val shellBackend: Shell.Backend = if (shizukuStatus == Shell.Status.Ready) Shell.Backend.BuiltIn else Shell.Backend.None,
    val wirelessPaired: Boolean = false,
    val pairingState: PairingUiState = PairingUiState.Idle,
    val reconnecting: Boolean = false,
) {
    val shellReady: Boolean get() = shizukuStatus == Shell.Status.Ready && shellBackend != Shell.Backend.None
    val shizukuReady: Boolean get() = shellReady
    val recordingReady: Boolean get() = isRecordingReady(shizukuStatus, shellBackend)
}

/**
 * 3-step Material 3 Expressive onboarding for Tring++ (designed for alt-store & sideload users):
 * 0. Welcome & offline capabilities
 * 1. Companion Tring app check + explicit Play Store & GitHub install links
 * 2. Built-in Wireless setup & permissions (2-sided call recording, Tap & Talk, Voicemail, screening & Hold for Me)
 */
@Composable
internal fun RecorderOnboarding(
    resumed: Int,
    onAskPermission: (String) -> Unit,
    onDone: () -> Unit,
    initialStep: Int = 0,
    stateOverride: RecorderOnboardingState? = null,
) {
    val context = LocalContext.current
    val shell by Shell.status.collectAsState()
    val backend by Shell.backend.collectAsState()
    val pairingState by AdbPairingService.state.collectAsState()
    val reconnecting by ShellAutoStarter.isConnecting.collectAsState()
    val state = stateOverride ?: remember(resumed, shell, backend, pairingState, reconnecting) {
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        RecorderOnboardingState(
            tringInstalled = TringLink.isInstalled(context),
            micGranted = has(Manifest.permission.RECORD_AUDIO),
            notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || has(Manifest.permission.POST_NOTIFICATIONS),
            contactsGranted = has(Manifest.permission.READ_CONTACTS),
            shizukuInstalled = Shell.isShizukuInstalled(context),
            shizukuStatus = shell,
            shellBackend = backend,
            wirelessPaired = ShellAutoStarter.isPaired(context),
            pairingState = pairingState,
            reconnecting = reconnecting,
        )
    }
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 2)) }
    var previous by remember { mutableIntStateOf(step) }
    var manualPairingOpen by remember { mutableStateOf(false) }

    fun goTo(next: Int) {
        previous = step
        step = next.coerceIn(0, 2)
    }

    fun open(intent: Intent) = runCatching { context.startActivity(intent) }

    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp, vertical = 12.dp),
        ) {
            // Top bar: back button, animated progress indicator, skip
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    IconButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        goTo(step - 1)
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = scheme.onSurface)
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
                Spacer(Modifier.weight(1f))
                OnboardingDots(total = 3, current = step)
                Spacer(Modifier.weight(1f))
                if (step < 2) {
                    TextButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onDone()
                    }) { Text("Skip") }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        val forward = targetState >= previous
                        val slide = motion.defaultSpatialSpec<IntOffset>()
                        if (forward) {
                            (slideInHorizontally(slide) { it / 3 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                                (slideOutHorizontally(slide) { -it / 4 } + fadeOut(motion.fastEffectsSpec()))
                        } else {
                            (slideInHorizontally(slide) { -it / 3 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                                (slideOutHorizontally(slide) { it / 4 } + fadeOut(motion.fastEffectsSpec()))
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    label = "recorder-onboarding",
                ) { page ->
                    when (page) {
                        0 -> WelcomeStep()
                        1 -> InstallTringStep(
                            installed = state.tringInstalled,
                            onInstallPlay = { TringLink.openPlayStore(context) },
                            onInstallGitHub = { TringLink.openGitHub(context) },
                            onOpenTring = { TringLink.openTring(context) },
                        )
                        else -> WirelessSetupStep(
                            state = state,
                            onStartPairing = { startWirelessPairingAndOpenSettings(context) },
                            onOpenWirelessDebugging = { openWirelessDebugging(context) },
                            onStopPairing = { AdbPairingService.stopSearch(context) },
                            onOpenManualPairing = { manualPairingOpen = true },
                            onReconnect = { ShellAutoStarter.tryAutoStartAsync(context) },
                            onOpenAboutPhone = { openAboutPhone(context) },
                            onOpenShizuku = {
                                context.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)?.let(::open)
                            },
                            onAllowShizuku = Shell::askPermission,
                            onAskMic = { onAskPermission(Manifest.permission.RECORD_AUDIO) },
                            onAskNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    onAskPermission(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onAskContacts = { onAskPermission(Manifest.permission.READ_CONTACTS) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Pinned bottom actions — primary CTA always visible without scrolling
            when (step) {
                0 -> {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            goTo(1)
                        },
                        contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                        modifier = Modifier.fillMaxWidth().height(58.dp),
                    ) { Text("Get started", style = MaterialTheme.typography.titleMedium) }
                }
                1 -> {
                    if (state.tringInstalled) {
                        Button(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                goTo(2)
                            },
                            contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                        ) { Text("Continue", style = MaterialTheme.typography.titleMedium) }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    TringLink.openPlayStore(context)
                                },
                                contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
                                modifier = Modifier.fillMaxWidth().height(56.dp),
                            ) {
                                Icon(Icons.Rounded.Shop, null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Install Tring on Google Play", style = MaterialTheme.typography.titleSmall)
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        TringLink.openGitHub(context)
                                    },
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Text("GitHub APK")
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, modifier = Modifier.size(15.dp))
                                }
                                TextButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        goTo(2)
                                    },
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) { Text("Skip for now") }
                            }
                        }
                    }
                }
                else -> {
                    val ready = state.shellReady
                    val needsPerm = state.shizukuStatus == Shell.Status.NeedsPermission
                    val listening = state.pairingState is PairingUiState.Searching || state.pairingState is PairingUiState.CodeReady
                    val busy = state.pairingState is PairingUiState.Pairing || state.pairingState is PairingUiState.Connecting || state.reconnecting
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        when {
                            ready -> {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        onDone()
                                    },
                                    contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                                    modifier = Modifier.fillMaxWidth().height(58.dp),
                                ) { Text("Start using Tring++", style = MaterialTheme.typography.titleMedium) }
                            }
                            needsPerm -> {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        Shell.askPermission()
                                    },
                                    contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                                    modifier = Modifier.fillMaxWidth().height(58.dp),
                                ) { Text("Allow Tring++ in Shizuku", style = MaterialTheme.typography.titleMedium) }
                                TextButton(onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onDone()
                                }) { Text("Set up later") }
                            }
                            state.wirelessPaired && state.pairingState is PairingUiState.Idle -> {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        ShellAutoStarter.tryAutoStartAsync(context)
                                    },
                                    enabled = !busy,
                                    contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                                    modifier = Modifier.fillMaxWidth().height(58.dp),
                                ) { Text(if (busy) "Connecting…" else "Reconnect", style = MaterialTheme.typography.titleMedium) }
                                TextButton(onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onDone()
                                }) { Text("Set up later") }
                            }
                            else -> {
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        if (listening) openWirelessDebugging(context) else startWirelessPairingAndOpenSettings(context)
                                    },
                                    enabled = !busy,
                                    contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                                    modifier = Modifier.fillMaxWidth().height(58.dp),
                                ) {
                                    Text(
                                        when {
                                            busy -> "Connecting…"
                                            listening -> "Open Wireless debugging"
                                            else -> "Start pairing"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                }
                                TextButton(onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onDone()
                                }) { Text("Set up later") }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }

    if (manualPairingOpen) {
        ManualPairingDialog(
            pairingState = state.pairingState,
            onPair = { port, code -> AdbPairingService.pairManual(context, port, code) },
            onDismiss = { manualPairingOpen = false },
        )
    }
}

@Composable
private fun OnboardingDots(total: Int, current: Int) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(total) { i ->
            val width by animateDpAsState(if (i == current) 26.dp else 8.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "r-dot-w")
            val color by animateColorAsState(
                if (i <= current) scheme.primary else scheme.surfaceContainerHighest,
                MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "r-dot-c",
            )
            Box(Modifier.height(8.dp).width(width).clip(CircleShape).background(color))
        }
    }
}

@Composable
private fun WelcomeStep() {
    val scheme = MaterialTheme.colorScheme
    var index by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            progress.snapTo(0f)
            index += 1
            progress.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 120f))
        }
    }
    val morph = remember(index) { Morph(onboardingShapes[index % onboardingShapes.size], onboardingShapes[(index + 1) % onboardingShapes.size]) }
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(20_000, easing = LinearEasing), RepeatMode.Restart), label = "spin",
    )
    val path = remember { Path() }
    val matrix = remember { Matrix() }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(4.dp))
            Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val side = size.minDimension
                    path.rewind()
                    morph.toPath(progress.value, path)
                    matrix.reset()
                    matrix.scale(side, side)
                    path.transform(matrix)
                    rotate(spin, Offset(side / 2f, side / 2f)) { drawPath(path, scheme.primaryContainer) }
                }
                Icon(Icons.Rounded.GraphicEq, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(50.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(scheme.secondaryContainer)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Lock, null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text("Private · 100% offline", style = MaterialTheme.typography.labelMedium, color = scheme.onSecondaryContainer)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Welcome to Tring++",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "The private add-on for Tring — on-device call recording, live screening, and AI call assist.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))

            val items = listOf(
                Triple(Icons.Rounded.Mic, "Call recording & transcripts", "Records calls locally with offline Hindi/English transcription and AI summaries."),
                Triple(Icons.Rounded.RecordVoiceOver, "Live call screening", "Answers unknown callers quietly so you can read why they're calling before picking up."),
                Triple(
                    Icons.Rounded.AutoAwesome,
                    if (CallAssist.IVR_ENABLED) "IVR menu & Hold for me" else "Hold for Me",
                    if (CallAssist.IVR_ENABLED) "Turns automated phone menus into tappable buttons and alerts you when a person joins."
                    else "Waits on hold for you and alerts you the moment a real person joins.",
                ),
            )
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items.forEachIndexed { idx, (icon, title, detail) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape(cardPosition(idx, items.size)))
                            .background(scheme.surfaceContainerLow)
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(CircleShape).background(scheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                            Spacer(Modifier.height(2.dp))
                            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        if (scroll.canScrollForward) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, scheme.surface))),
            )
        }
    }
}

@Composable
private fun InstallTringStep(
    installed: Boolean,
    onInstallPlay: () -> Unit,
    onInstallGitHub: () -> Unit,
    onOpenTring: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val green = Color(0xFF1E8E3E)

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(if (installed) green.copy(alpha = 0.16f) else scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (installed) Icons.Rounded.CheckCircle else Icons.Rounded.Call,
                    null,
                    tint = if (installed) green else scheme.onPrimaryContainer,
                    modifier = Modifier.size(36.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                if (installed) "Tring is connected" else "Requires Tring",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (installed) {
                    if (CallAssist.IVR_ENABLED) {
                        "Tring is already on this phone. Record buttons, IVR menus, Hold for Me, and call screening connect automatically inside Tring's call screen."
                    } else {
                        "Tring is already on this phone. Record buttons, Hold for Me, and call screening connect automatically inside Tring's call screen."
                    }
                } else {
                    "Tring++ is the companion add-on for Tring (Phone & SMS). Install Tring first — Tring++ unlocks call recording, live screening, and call assist that Play Store doesn't allow in the main app."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))

            if (installed) {
                Surface(
                    color = scheme.surfaceContainerLow,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = green, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Tring Phone & SMS", style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                            Text("Installed and ready to link", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        FilledTonalButton(onClick = onOpenTring) { Text("Open") }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    CompanionBenefitRow(
                        icon = Icons.Rounded.Mic,
                        title = "In-call Record button & auto-record",
                        detail = "Record calls with one tap or per-contact rules right inside Tring.",
                        shape = cardShape(cardPosition(0, 2)),
                    )
                    CompanionBenefitRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = if (CallAssist.IVR_ENABLED) "Live IVR menus & Hold for Me" else "Hold for Me & live screening",
                        detail = if (CallAssist.IVR_ENABLED) "Phone menu buttons and Hold for Me alerts live on Tring's call screen."
                        else "Hold for Me alerts and live call screening connect right into Tring's call screen.",
                        shape = cardShape(cardPosition(1, 2)),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Install Tring from Google Play or grab the GitHub APK, then come right back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        if (scroll.canScrollForward) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, scheme.surface))),
            )
        }
    }
}

@Composable
private fun CompanionBenefitRow(icon: ImageVector, title: String, detail: String, shape: Shape) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerLow)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WirelessSetupStep(
    state: RecorderOnboardingState,
    onStartPairing: () -> Unit,
    onOpenWirelessDebugging: () -> Unit,
    onStopPairing: () -> Unit,
    onOpenManualPairing: () -> Unit,
    onReconnect: () -> Unit,
    onOpenAboutPhone: () -> Unit,
    onOpenShizuku: () -> Unit,
    onAllowShizuku: () -> Unit,
    onAskMic: () -> Unit,
    onAskNotifications: () -> Unit,
    onAskContacts: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val shell = state.shizukuStatus
    val connected = state.shellReady
    val listening = state.pairingState is PairingUiState.Searching || state.pairingState is PairingUiState.CodeReady
    val busy = state.pairingState is PairingUiState.Pairing || state.pairingState is PairingUiState.Connecting || state.reconnecting
    val showNotes = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val showReconnectOnly = !connected && state.wirelessPaired && state.pairingState is PairingUiState.Idle

    val primaryRows = buildList<@Composable (Shape) -> Unit> {
        when {
            connected -> {
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.CheckCircle,
                        title = connectedPillLabel(state.shellBackend),
                        detail = if (CallAssist.IVR_ENABLED) {
                            "${connectedBackendLabel(state.shellBackend)} — 2-sided call recording, Tap & Talk, Voicemail, screening & IVR are ready."
                        } else {
                            "${connectedBackendLabel(state.shellBackend)} — 2-sided call recording, Tap & Talk, Voicemail & screening are ready."
                        },
                        badge = "Ready",
                        done = true,
                        actionLabel = null,
                        shape = shape,
                    ) {}
                }
            }
            showReconnectOnly -> {
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Refresh,
                        title = if (busy) "Reconnecting…" else "Reconnect call audio",
                        detail = "Turn on Wi-Fi or toggle Wireless debugging to reconnect.",
                        badge = "Paired",
                        done = false,
                        actionLabel = if (busy) "…" else "Reconnect",
                        enabled = !busy,
                        shape = shape,
                    ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onReconnect() }
                }
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Wifi,
                        title = "Pair again",
                        detail = "Start Wireless setup or enter a new port & 6-digit code manually.",
                        badge = "Wireless setup",
                        done = false,
                        actionLabel = "Manual",
                        enabled = !busy,
                        shape = shape,
                    ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onOpenManualPairing() }
                }
            }
            else -> {
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Wifi,
                        title = "1 · Start pairing",
                        detail = "Starts Tring++'s code notification and opens Developer options → Wireless debugging.",
                        badge = "Step 1",
                        done = listening || busy,
                        actionLabel = if (listening) "Open" else "Start",
                        enabled = !busy,
                        shape = shape,
                    ) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        if (listening) onOpenWirelessDebugging() else onStartPairing()
                    }
                }
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Pin,
                        title = "2 · Pair with 6-digit code",
                        detail = "Tick \"Always allow on this network\", tap Pair device with pairing code, and type the 6-digit code in Tring++'s notification.",
                        badge = "Step 2",
                        done = state.pairingState is PairingUiState.Connecting || connected,
                        actionLabel = "Manual",
                        enabled = !busy,
                        shape = shape,
                    ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onOpenManualPairing() }
                }
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "3 · Ready automatically",
                        detail = when (shell) {
                            Shell.Status.NoCallAudio -> "Connected, though this device restricts call audio."
                            else -> "Status flips to Connected — unlocks 2-sided call recording, Tap & Talk & Voicemail, and auto-reconnects after reboots on Wi-Fi."
                        },
                        badge = "Step 3",
                        done = connected,
                        actionLabel = null,
                        enabled = false,
                        shape = shape,
                    ) {}
                }
            }
        }
    }

    val fallbackRows = buildList<@Composable (Shape) -> Unit> {
        if (shouldShowShizukuFallback(shell, state.shizukuInstalled)) {
            if (shell == Shell.Status.NeedsPermission) {
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Shield,
                        title = "Allow Tring++ in Shizuku",
                        detail = "Shizuku is already running on this phone — one tap to connect.",
                        badge = "Shizuku",
                        done = false,
                        actionLabel = "Allow",
                        shape = shape,
                    ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAllowShizuku() }
                }
            } else {
                add { shape ->
                    OnboardCheckRow(
                        icon = Icons.Rounded.Shield,
                        title = "Already use Shizuku?",
                        detail = "Open Shizuku to connect instead of built-in Wireless setup.",
                        badge = "Optional",
                        done = false,
                        actionLabel = "Open",
                        shape = shape,
                    ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onOpenShizuku() }
                }
            }
        }
    }

    val optionalRows = buildList<@Composable (Shape) -> Unit> {
        if (showNotes) {
            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Notifications",
                    detail = "Shows the 6-digit pairing code prompt and saved-call alerts.",
                    badge = "Recommended",
                    done = state.notificationsGranted,
                    actionLabel = "Allow",
                    shape = shape,
                ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAskNotifications() }
            }
        }
        add { shape ->
            OnboardCheckRow(
                icon = Icons.Rounded.Mic,
                title = "Microphone",
                detail = "For voice prompts, custom greetings, and live screening.",
                badge = "Optional",
                done = state.micGranted,
                actionLabel = "Allow",
                shape = shape,
            ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAskMic() }
        }
        add { shape ->
            OnboardCheckRow(
                icon = Icons.Rounded.Contacts,
                title = "Contacts",
                detail = "Shows caller names and photos on your recordings.",
                badge = "Optional",
                done = state.contactsGranted,
                actionLabel = "Allow",
                shape = shape,
            ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAskContacts() }
        }
    }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(if (connected) scheme.primaryContainer else scheme.tertiaryContainer)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (connected) Icons.Rounded.CheckCircle else Icons.Rounded.Wifi,
                    null,
                    tint = if (connected) scheme.onPrimaryContainer else scheme.onTertiaryContainer,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    if (connected) connectedPillLabel(state.shellBackend) else "Built-in · No extra apps",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (connected) scheme.onPrimaryContainer else scheme.onTertiaryContainer,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    connected -> "Call recording is ready"
                    showReconnectOnly -> "Reconnect call audio"
                    else -> "Wireless setup"
                },
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    connected -> if (CallAssist.IVR_ENABLED) {
                        "2-sided call recording, Tap & Talk, Voicemail, live screening, IVR menus, and Hold for Me are unlocked."
                    } else {
                        "2-sided call recording, Tap & Talk, Voicemail, live screening, and Hold for Me are unlocked."
                    }
                    showReconnectOnly -> "Already paired on this phone. Turn on Wi-Fi or toggle Wireless debugging to reconnect."
                    else -> "Takes ~30 seconds once on Wi-Fi — unlocks 2-sided call recording, Tap & Talk, and Voicemail with zero extra apps."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))

            if (!connected && state.pairingState !is PairingUiState.Idle) {
                PairingStatusBanner(
                    pairingState = state.pairingState,
                    onStop = onStopPairing,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                primaryRows.forEachIndexed { idx, row -> row(cardShape(cardPosition(idx, primaryRows.size))) }
            }

            if (!connected && !showReconnectOnly) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onOpenAboutPhone()
                }) {
                    Text(
                        "No Developer options? Open About phone → tap Build number 7 times",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            if (fallbackRows.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    fallbackRows.forEachIndexed { idx, row -> row(cardShape(cardPosition(idx, fallbackRows.size))) }
                }
            }

            Spacer(Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                optionalRows.forEachIndexed { idx, row -> row(cardShape(cardPosition(idx, optionalRows.size))) }
            }

            Spacer(Modifier.height(16.dp))
        }
        if (scroll.canScrollForward) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, scheme.surface))),
            )
        }
    }
}

@Composable
private fun OnboardCheckRow(
    icon: ImageVector,
    title: String,
    detail: String,
    badge: String,
    done: Boolean,
    actionLabel: String?,
    shape: Shape,
    enabled: Boolean = true,
    onAction: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconBg by animateColorAsState(if (done) scheme.primary else scheme.surfaceContainerHighest, label = "ob-bg")
    val iconTint by animateColorAsState(if (done) scheme.onPrimary else scheme.onSurfaceVariant, label = "ob-tint")
    val clickableRow = enabled && !done && actionLabel != null
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerLow)
            .clickable(enabled = clickableRow, onClick = onAction)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(iconBg), contentAlignment = Alignment.Center) {
            AnimatedContent(done, transitionSpec = { (scaleIn(initialScale = 0.7f) + fadeIn()) togetherWith fadeOut() }, label = "ob-chk") { checked ->
                Icon(if (checked) Icons.Rounded.Check else icon, null, tint = iconTint, modifier = Modifier.size(19.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (!done) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (badge == "Required" || badge == "Recommended" || badge.startsWith("Step")) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        if (!done && actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onAction, enabled = enabled, modifier = Modifier.heightIn(min = 38.dp)) {
                Text(actionLabel)
            }
        }
    }
}
