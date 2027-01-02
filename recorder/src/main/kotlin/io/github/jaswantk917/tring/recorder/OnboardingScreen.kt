package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shop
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import kotlinx.coroutines.delay

private val onboardingShapes = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny,
    MaterialShapes.Flower, MaterialShapes.SoftBurst, MaterialShapes.Cookie6Sided,
)

private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
private const val SHIZUKU_URL = "https://shizuku.rikka.app/download/"

/** Live snapshot of Tring++ setup progress, passed in or derived from the current Context. */
data class RecorderOnboardingState(
    val tringInstalled: Boolean,
    val micGranted: Boolean,
    val notificationsGranted: Boolean,
    val contactsGranted: Boolean,
    val accessibilityOn: Boolean,
    val shizukuInstalled: Boolean,
    val shizukuStatus: Shell.Status,
) {
    val shizukuReady: Boolean get() = shizukuStatus == Shell.Status.Ready
    val recordingReady: Boolean
        get() = isRecordingReady(
            shizukuReady = shizukuReady,
            micGranted = micGranted,
            accessibilityOn = accessibilityOn,
        )
}

/**
 * 4-step Material 3 Expressive onboarding for Tring++ (designed for alt-store & sideload users):
 * 0. Welcome & offline capabilities
 * 1. Companion Tring app check + explicit Play Store & GitHub install links
 * 2. Call recording setup (Shizuku-first with zero Accessibility, plus Accessibility fallback)
 * 3. Shizuku setup (2-sided recording, Tap & Talk, Voicemail, screening & Hold for Me)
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
    val state = stateOverride ?: remember(resumed, shell) {
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        RecorderOnboardingState(
            tringInstalled = TringLink.isInstalled(context),
            micGranted = has(Manifest.permission.RECORD_AUDIO),
            notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || has(Manifest.permission.POST_NOTIFICATIONS),
            contactsGranted = has(Manifest.permission.READ_CONTACTS),
            accessibilityOn = recorderOn(context),
            shizukuInstalled = runCatching { context.packageManager.getPackageInfo(SHIZUKU_PKG, 0) }.isSuccess,
            shizukuStatus = shell,
        )
    }
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 3)) }
    var previous by remember { mutableIntStateOf(step) }

    fun goTo(next: Int) {
        previous = step
        step = next.coerceIn(0, 3)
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
                OnboardingDots(total = 4, current = step)
                Spacer(Modifier.weight(1f))
                if (step < 3) {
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
                        2 -> RecordingSetupStep(
                            state = state,
                            onSetupShizuku = {
                                if (state.shizukuStatus == Shell.Status.NeedsPermission) {
                                    Shell.askPermission()
                                } else {
                                    goTo(3)
                                }
                            },
                            onAskMic = { onAskPermission(Manifest.permission.RECORD_AUDIO) },
                            onAskNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    onAskPermission(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onAskContacts = { onAskPermission(Manifest.permission.READ_CONTACTS) },
                            onOpenAccessibility = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                            onOpenAppInfo = {
                                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                            },
                        )
                        else -> ShizukuStep(
                            shizukuInstalled = state.shizukuInstalled,
                            shell = state.shizukuStatus,
                            accessibilityOn = state.accessibilityOn,
                            onOpenOrInstallShizuku = {
                                val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)
                                open(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_URL)))
                            },
                            onAllowShizuku = Shell::askPermission,
                            onOpenAccessibility = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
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
                2 -> {
                    val shizukuBlocked = state.shizukuStatus == Shell.Status.NoCallAudio
                    val nextLabel = when {
                        state.recordingReady -> "Continue"
                        state.shizukuStatus == Shell.Status.NeedsPermission -> "Allow Shizuku"
                        !shizukuBlocked -> "Set up with Shizuku"
                        !state.micGranted -> "Allow Microphone"
                        !state.accessibilityOn -> "Open Accessibility settings"
                        else -> "Continue"
                    }
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Button(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                when {
                                    state.recordingReady -> goTo(3)
                                    state.shizukuStatus == Shell.Status.NeedsPermission -> Shell.askPermission()
                                    !shizukuBlocked -> goTo(3)
                                    !state.micGranted -> onAskPermission(Manifest.permission.RECORD_AUDIO)
                                    !state.accessibilityOn -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    else -> goTo(3)
                                }
                            },
                            contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                        ) { Text(nextLabel, style = MaterialTheme.typography.titleMedium) }
                        if (!state.recordingReady) {
                            TextButton(onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                goTo(3)
                            }) { Text("Set up later") }
                        }
                    }
                }
                else -> {
                    val ready = state.shizukuReady
                    val needsPerm = state.shizukuStatus == Shell.Status.NeedsPermission
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (needsPerm) {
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
                            }) { Text("Finish without Shizuku") }
                        } else {
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                    onDone()
                                },
                                contentPadding = ButtonDefaults.contentPaddingFor(58.dp),
                                modifier = Modifier.fillMaxWidth().height(58.dp),
                            ) {
                                Text(
                                    if (ready || state.recordingReady) "Start using Tring++" else "Finish (set up Shizuku later)",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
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
                            .clip(onboardGroupShape(idx, items.size))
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
                        shape = onboardGroupShape(0, 2),
                    )
                    CompanionBenefitRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = if (CallAssist.IVR_ENABLED) "Live IVR menus & Hold for Me" else "Hold for Me & live screening",
                        detail = if (CallAssist.IVR_ENABLED) "Phone menu buttons and Hold for Me alerts live on Tring's call screen."
                        else "Hold for Me alerts and live call screening connect right into Tring's call screen.",
                        shape = onboardGroupShape(1, 2),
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
private fun CompanionBenefitRow(icon: ImageVector, title: String, detail: String, shape: RoundedCornerShape) {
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
private fun RecordingSetupStep(
    state: RecorderOnboardingState,
    onSetupShizuku: () -> Unit,
    onAskMic: () -> Unit,
    onAskNotifications: () -> Unit,
    onAskContacts: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val showNotes = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val shizukuBlocked = state.shizukuStatus == Shell.Status.NoCallAudio

    val rows = buildList<@Composable (RoundedCornerShape) -> Unit> {
        if (state.shizukuReady) {
            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.Bolt,
                    title = "Call recording via Shizuku",
                    detail = "Two-sided audio active · Accessibility stays off for Google Pay & banking.",
                    badge = "Ready",
                    done = true,
                    actionLabel = "On",
                    shape = shape,
                ) {}
            }
        } else {
            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.Bolt,
                    title = if (state.shizukuStatus == Shell.Status.NeedsPermission) {
                        "Allow Tring++ in Shizuku"
                    } else {
                        "Shizuku (no Accessibility)"
                    },
                    detail = when (state.shizukuStatus) {
                        Shell.Status.NoCallAudio -> "This phone restricts Shizuku call audio — use the fallback below."
                        Shell.Status.Starting -> "Connecting to Shizuku…"
                        else -> "2-sided recording, Tap & Talk & Voicemail · best for Google Pay & banking."
                    },
                    badge = if (shizukuBlocked) "Unavailable" else "Recommended",
                    done = false,
                    actionLabel = if (state.shizukuStatus == Shell.Status.NeedsPermission) "Allow" else "Set up",
                    shape = shape,
                    enabled = !shizukuBlocked && state.shizukuStatus != Shell.Status.Starting,
                ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onSetupShizuku() }
            }
        }

        if (showNotes) {
            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Notifications",
                    detail = "Lets you know when a call recording is saved.",
                    badge = "Recommended",
                    done = state.notificationsGranted,
                    actionLabel = "Allow",
                    shape = shape,
                ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAskNotifications() }
            }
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

        if (!state.shizukuReady) {
            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.Mic,
                    title = "Microphone",
                    detail = if (shizukuBlocked) {
                        "Required for Accessibility call recording."
                    } else {
                        "Needed only for Accessibility fallback or live screening."
                    },
                    badge = if (shizukuBlocked) "Required" else "Fallback",
                    done = state.micGranted,
                    actionLabel = "Allow",
                    shape = shape,
                ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAskMic() }
            }

            add { shape ->
                OnboardCheckRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    title = "Accessibility service",
                    detail = "Fallback for non-Shizuku phones. Never reads your screen.",
                    badge = if (shizukuBlocked) "Required" else "Fallback",
                    done = state.accessibilityOn,
                    actionLabel = "Open",
                    shape = shape,
                ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onOpenAccessibility() }
            }
        }
    }

    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(4.dp))
            Text(
                if (state.shizukuReady) "Call recording is ready" else "Turn on call recording",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (state.shizukuReady) {
                    "Shizuku records both sides with Accessibility completely off — keeping Google Pay & banking apps happy."
                } else {
                    "Use Shizuku for 2-sided recording, Tap & Talk & Voicemail without Accessibility — or use the fallback below on non-Shizuku phones."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                rows.forEachIndexed { idx, row -> row(onboardGroupShape(idx, rows.size)) }
            }

            // Helpful tip when Shizuku is already ready and Accessibility is still enabled
            AnimatedVisibility(
                state.shizukuReady && state.accessibilityOn,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    color = scheme.tertiaryContainer.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "You can turn off Accessibility",
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.onTertiaryContainer,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Not needed with Shizuku — turning Accessibility off fixes Google Pay & banking app blocks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onTertiaryContainer,
                        )
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = onOpenAccessibility) { Text("Open Accessibility settings") }
                    }
                }
            }

            // Helpful Android 13+ sideload/alt-store guide when using the Accessibility fallback
            AnimatedVisibility(
                !state.shizukuReady && !state.accessibilityOn,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    color = scheme.tertiaryContainer.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "Accessibility greyed out?",
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.onTertiaryContainer,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Using the Accessibility fallback on Android 13+? Tap Open App info → tap ⋮ (top right) → Allow restricted settings, then come back to enable Tring++.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onTertiaryContainer,
                        )
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = onOpenAppInfo) { Text("Open App info") }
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
private fun ShizukuStep(
    shizukuInstalled: Boolean,
    shell: Shell.Status,
    accessibilityOn: Boolean,
    onOpenOrInstallShizuku: () -> Unit,
    onAllowShizuku: () -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val running = shell != Shell.Status.NotRunning
    val connected = shell == Shell.Status.Ready

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .clip(CircleShape)
                .background(scheme.tertiaryContainer)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Bolt, null, tint = scheme.onTertiaryContainer, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text("Recommended · No Accessibility", style = MaterialTheme.typography.labelMedium, color = scheme.onTertiaryContainer)
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "Two-sided recording & assist",
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            color = scheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (CallAssist.IVR_ENABLED) {
                "Connect Shizuku once for 2-sided call recording, Tap & Talk, Voicemail, live screening, IVR menus, and Hold for Me — all with Accessibility off (best for Google Pay & banking)."
            } else {
                "Connect Shizuku once for 2-sided call recording, Tap & Talk, Voicemail, live screening, and Hold for Me — all with Accessibility off (best for Google Pay & banking)."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            OnboardCheckRow(
                icon = Icons.Rounded.Bolt,
                title = if (shizukuInstalled) "Start Shizuku" else "Install Shizuku",
                detail = when {
                    running -> "Shizuku service is running."
                    shizukuInstalled -> "Open Shizuku and start via Wireless Debugging."
                    else -> "Free open-source helper — enables 2-sided call audio without root or Accessibility."
                },
                badge = "Recommended",
                done = running,
                actionLabel = if (shizukuInstalled) "Open" else "Get",
                shape = onboardGroupShape(0, 2),
            ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onOpenOrInstallShizuku() }

            OnboardCheckRow(
                icon = Icons.Rounded.AutoAwesome,
                title = "Allow Tring++ in Shizuku",
                detail = when (shell) {
                    Shell.Status.Ready -> if (CallAssist.IVR_ENABLED) {
                        "Connected! 2-sided recording, Tap & Talk, Voicemail, screening & IVR are ready."
                    } else {
                        "Connected! 2-sided recording, Tap & Talk, Voicemail & screening are ready."
                    }
                    Shell.Status.NoCallAudio -> "Connected, though this device restricts call audio — use the Accessibility fallback."
                    Shell.Status.Starting -> "Connecting to Shizuku…"
                    else -> "One tap once Shizuku is running."
                },
                badge = "Recommended",
                done = connected,
                actionLabel = "Allow",
                enabled = shell == Shell.Status.NeedsPermission,
                shape = onboardGroupShape(1, 2),
            ) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onAllowShizuku() }
        }

        AnimatedVisibility(
            connected && accessibilityOn,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Surface(
                color = scheme.tertiaryContainer.copy(alpha = 0.72f),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        "Turn off Accessibility",
                        style = MaterialTheme.typography.titleSmall,
                        color = scheme.onTertiaryContainer,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "Shizuku handles call recording now — turning Accessibility off fixes Google Pay & banking apps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onTertiaryContainer,
                    )
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = onOpenAccessibility) { Text("Open Accessibility settings") }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "Not using Shizuku? Accessibility fallback stays available anytime in Tring++ Settings.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun OnboardCheckRow(
    icon: ImageVector,
    title: String,
    detail: String,
    badge: String,
    done: Boolean,
    actionLabel: String,
    shape: RoundedCornerShape,
    enabled: Boolean = true,
    onAction: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconBg by animateColorAsState(if (done) scheme.primary else scheme.surfaceContainerHighest, label = "ob-bg")
    val iconTint by animateColorAsState(if (done) scheme.onPrimary else scheme.onSurfaceVariant, label = "ob-tint")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerLow)
            .clickable(enabled = enabled && !done, onClick = onAction)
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
                    color = if (badge == "Required" || badge == "Recommended") scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        if (!done) {
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onAction, enabled = enabled, modifier = Modifier.heightIn(min = 38.dp)) {
                Text(actionLabel)
            }
        }
    }
}

private fun onboardGroupShape(index: Int, count: Int): RoundedCornerShape = when {
    count <= 1 -> RoundedCornerShape(24.dp)
    index == 0 -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
    index == count - 1 -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
    else -> RoundedCornerShape(6.dp)
}
