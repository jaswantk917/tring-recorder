package io.github.jaswantk917.tring.recorder

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Full-screen live call handler over the lock screen: Call Screening, Live Voicemail, and
 * interactive Tap & Talk (read what the caller says + send spoken replies).
 */
class ScreenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Back leaves the active call alive in its notification + Recents instead of closing the screen
        onBackPressedDispatcher.addCallback(this) {
            if (Screening.isActive()) moveTaskToBack(true) else finishAndRemoveTask()
        }
        setContent {
            RecorderTheme {
                val live by Screening.live.collectAsState()
                LaunchedEffect(live == null, live?.stage) {
                    when (live?.stage) {
                        null, Screening.Stage.Connected -> finishAndRemoveTask()
                        Screening.Stage.Ended -> {
                            delay(2_400)
                            finishAndRemoveTask()
                        }
                        else -> Unit
                    }
                }
                live?.let {
                    ScreenPage(
                        live = it,
                        onPickUp = Screening::pickUp,
                        onHangUp = Screening::hangUp,
                        onReply = Screening::reply,
                        onCycleVoiceLang = Screening::cycleVoiceLang,
                        onDraftChange = Screening::updateDraft,
                        onGoodbyeAndEnd = Screening::sayGoodbyeAndEnd,
                    )
                }
            }
        }
    }
}

private val AnswerGreen = Color(0xFF1E8E3E)
private val HangUpRed = Color(0xFFD93025)

private fun title(live: Screening.Live) = when (live.stage) {
    Screening.Stage.Greeting -> "Asking who it is"
    Screening.Stage.Listening -> "Listening"
    Screening.Stage.Deciding -> "Thinking it over"
    Screening.Stage.Ringing -> "This one's for you"
    Screening.Stage.Message -> "Taking a message"
    Screening.Stage.Meeting -> "Tap & Talk"
    Screening.Stage.Connected -> "Connected"
    Screening.Stage.Ended -> when {
        live.saved && live.meetingSession -> "Tap & Talk call saved"
        live.saved -> "Message saved"
        else -> "Call ended"
    }
}

private fun hint(live: Screening.Live) = when (live.stage) {
    Screening.Stage.Greeting -> "Your phone answered quietly. They can't hear you."
    Screening.Stage.Listening -> "Their words appear here as they speak."
    Screening.Stage.Deciding -> "Deciding if it's worth ringing you."
    Screening.Stage.Ringing -> live.reason ?: "Pick up whenever you like."
    Screening.Stage.Message -> live.reason ?: "They're leaving a message."
    Screening.Stage.Meeting -> live.reason ?: "Silent on your side · Tap or type to speak to them."
    Screening.Stage.Connected -> ""
    Screening.Stage.Ended -> if (live.saved) "It's in your recordings." else "Nothing was said."
}

@Composable
internal fun ScreenPage(
    live: Screening.Live,
    onPickUp: () -> Unit,
    onHangUp: () -> Unit,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
    onReply: (text: String, quickReplyId: String?) -> Boolean = { _, _ -> true },
    onCycleVoiceLang: () -> Unit = {},
    onDraftChange: (String) -> Unit = {},
    onGoodbyeAndEnd: () -> Boolean = { true },
) {
    if (live.stage == Screening.Stage.Meeting) {
        MeetingCallPage(
            live = live,
            onPickUp = onPickUp,
            onHangUp = onHangUp,
            onReply = onReply,
            onCycleVoiceLang = onCycleVoiceLang,
            onDraftChange = onDraftChange,
            onGoodbyeAndEnd = onGoodbyeAndEnd,
            topPadding = topPadding,
        )
        return
    }

    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val ringing = live.stage == Screening.Stage.Ringing
    val over = live.stage == Screening.Stage.Ended
    val motion = MaterialTheme.motionScheme
    val glow by animateColorAsState(if (ringing) scheme.primary.copy(alpha = 0.3f) else scheme.surfaceContainerHigh, motion.slowEffectsSpec(), label = "glow")
    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to glow, 0.55f to scheme.surface))) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = topPadding).padding(horizontal = 24.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pulse(active = !over)
                    Spacer(Modifier.width(10.dp))
                    Text(live.who, style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                AnimatedContent(
                    title(live),
                    transitionSpec = {
                        (fadeIn(motion.defaultEffectsSpec()) + slideInVertically(motion.defaultSpatialSpec()) { it / 4 }) togetherWith
                            (fadeOut(motion.fastEffectsSpec()) + slideOutVertically(motion.fastSpatialSpec()) { -it / 4 })
                    },
                    label = "stage",
                    modifier = Modifier.padding(top = 20.dp),
                ) { Text(it, style = MaterialTheme.typography.displaySmall, color = scheme.onSurface) }
                AnimatedContent(hint(live), transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) }, label = "hint", modifier = Modifier.padding(top = 8.dp)) {
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.TopStart) {
                    if (live.words.isBlank()) {
                        if (!over) VoiceBars(Modifier.align(Alignment.Center))
                    } else {
                        Spoken(live.words)
                    }
                }
                AnimatedVisibility(!over && live.canReply) {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        Text(
                            "Or reply with Tap & Talk",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        QuickReplyStrip(
                            callContext = live.callContext,
                            enabled = !live.replyQueueFull,
                            onSelect = { reply ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onReply(reply.spoken, reply.id)
                            },
                        )
                    }
                }
                AnimatedVisibility(!over) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val press = remember { MutableInteractionSource() }
                        val pressed by press.collectIsPressedAsState()
                        val size by animateFloatAsState(if (pressed) 0.97f else 1f, label = "press")
                        Button(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                onPickUp()
                            },
                            interactionSource = press,
                            colors = ButtonDefaults.buttonColors(containerColor = AnswerGreen, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).scale(size),
                        ) {
                            Icon(Icons.Rounded.Call, null)
                            Spacer(Modifier.width(10.dp))
                            Text("Pick up", style = MaterialTheme.typography.titleMedium)
                        }
                        Button(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onHangUp()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = HangUpRed, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) {
                            Icon(Icons.Rounded.CallEnd, null)
                            Spacer(Modifier.width(10.dp))
                            Text("Hang up", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive Tap & Talk layout: caller + voice actions pinned cleanly at the top (so the
 * keyboard never hides Hang up / Switch to voice), scrollable chat bubbles in the middle,
 * context-aware 1-tap quick replies and message composer docked above the IME.
 */
@Composable
private fun MeetingCallPage(
    live: Screening.Live,
    onPickUp: () -> Unit,
    onHangUp: () -> Unit,
    onReply: (text: String, quickReplyId: String?) -> Boolean,
    onCycleVoiceLang: () -> Unit,
    onDraftChange: (String) -> Unit,
    onGoodbyeAndEnd: () -> Boolean,
    topPadding: androidx.compose.ui.unit.Dp,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val draft = rememberTextFieldState(initialText = live.draft)
    val listState = rememberLazyListState()

    LaunchedEffect(draft) {
        snapshotFlow { draft.text.toString() }.collect { text ->
            onDraftChange(text)
        }
    }
    LaunchedEffect(live.ending) {
        if (live.ending && draft.text.isNotEmpty()) {
            draft.clearText()
        }
    }

    val entries = live.entries
    val latestText = entries.lastOrNull()?.text.orEmpty()
    LaunchedEffect(entries.size, latestText.length) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.lastIndex)
        }
    }

    fun sendDraft() {
        val clean = draft.text.toString().trim()
        if (clean.isEmpty() || live.replyQueueFull || live.ending) return
        if (onReply(clean, null)) {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            draft.clearText()
            onDraftChange("")
        }
    }

    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to scheme.primaryContainer.copy(alpha = 0.24f), 0.35f to scheme.surface)),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(top = topPadding),
            ) {
                // Top bar: caller identity + Switch to voice + Hang up (always reachable above IME)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Pulse(active = true)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            live.who,
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (live.ending) "Saying goodbye…" else "Tap & Talk · silent",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (live.ending) scheme.primary else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .background(AnswerGreen)
                            .clickable(role = Role.Button) {
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                onPickUp()
                            }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Call, contentDescription = "Switch to voice", tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Voice", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(HangUpRed)
                            .clickable(role = Role.Button) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onHangUp()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.CallEnd, contentDescription = "Hang up", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }

                // Live conversation feed
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (entries.isEmpty()) {
                        Column(
                            Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            VoiceBars()
                            Text(
                                live.reason ?: "They can't hear your room.\nTheir words appear here as they speak.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(entries, key = { it.id }) { entry ->
                                when (entry) {
                                    is MeetingTranscript.Entry.Caller -> CallerBubble(entry)
                                    is MeetingTranscript.Entry.You -> ReplyBubble(entry)
                                }
                            }
                        }
                    }
                }

                // Context-aware 1-tap quick replies + pinned 1-tap "Bye & end" action
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickReplyStrip(
                        callContext = live.callContext,
                        enabled = !live.replyQueueFull && !live.ending,
                        contentPadding = PaddingValues(start = 16.dp, end = 8.dp),
                        onSelect = { reply ->
                            if (onReply(reply.spoken, reply.id)) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        Modifier
                            .padding(end = 16.dp)
                            .graphicsLayer { alpha = if (live.ending) 0.55f else 1f }
                            .clip(CircleShape)
                            .background(scheme.tertiaryContainer)
                            .border(1.dp, scheme.tertiary.copy(alpha = 0.35f), CircleShape)
                            .clickable(enabled = !live.ending, role = Role.Button) {
                                if (onGoodbyeAndEnd()) {
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.WavingHand,
                            contentDescription = "Say goodbye and end",
                            tint = scheme.onTertiaryContainer,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (live.ending) "Ending…" else "Bye & end",
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onTertiaryContainer,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                AnimatedVisibility(visible = live.replyQueueFull && !live.ending) {
                    Text(
                        "1 reply queued up next — wait a moment to send another",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }

                // Composer bar: voice language chip + text box + Send
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .height(44.dp)
                            .graphicsLayer { alpha = if (live.ending) 0.45f else 1f }
                            .clip(CircleShape)
                            .background(scheme.surfaceContainerHigh)
                            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.5f), CircleShape)
                            .clickable(enabled = !live.ending, role = Role.Button) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onCycleVoiceLang()
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            live.voiceLang.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.primary,
                            maxLines = 1,
                        )
                    }

                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 46.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(scheme.surfaceContainerHigh)
                            .then(
                                if (LocalAmoled.current) {
                                    Modifier.border(1.dp, scheme.outlineVariant.copy(alpha = 0.28f), RoundedCornerShape(24.dp))
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draft.text.isEmpty()) {
                            Text(
                                if (live.ending) "Saying goodbye…" else "Type to speak…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            state = draft,
                            enabled = !live.ending,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                            cursorBrush = SolidColor(scheme.primary),
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences,
                                imeAction = ImeAction.Send,
                            ),
                            onKeyboardAction = { sendDraft() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    val canSend = draft.text.isNotBlank() && !live.replyQueueFull && !live.ending
                    Box(
                        Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(if (canSend) scheme.primary else scheme.surfaceContainerHighest)
                            .clickable(enabled = canSend, role = Role.Button, onClick = ::sendDraft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Speak reply",
                            tint = if (canSend) scheme.onPrimary else scheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CallerBubble(entry: MeetingTranscript.Entry.Caller) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Column(
            Modifier
                .widthIn(max = 310.dp)
                .clip(shape)
                .background(scheme.surfaceContainerHigh)
                .then(
                    if (LocalAmoled.current) {
                        Modifier.border(1.dp, scheme.outlineVariant.copy(alpha = 0.25f), shape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .animateContentSize(),
        ) {
            Text(
                entry.text,
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurface,
            )
            if (entry.live) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pulse(active = true)
                    Spacer(Modifier.width(6.dp))
                    Text("Speaking", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ReplyBubble(entry: MeetingTranscript.Entry.You) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp))
                .background(scheme.primaryContainer)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                entry.text,
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (entry.state == MeetingTranscript.ReplyState.Speaking) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                } else if (entry.state == MeetingTranscript.ReplyState.Queued) {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer.copy(alpha = 0.72f),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                } else if (entry.recordedVoice) {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer.copy(alpha = 0.72f),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                val prefix = if (entry.recordedVoice) "Your voice · " else ""
                val statusText = when (entry.state) {
                    MeetingTranscript.ReplyState.Queued -> "Up next…"
                    MeetingTranscript.ReplyState.Preparing -> "Preparing…"
                    MeetingTranscript.ReplyState.Speaking -> "${prefix}Speaking…"
                    MeetingTranscript.ReplyState.Spoken -> "${prefix}Spoken"
                    MeetingTranscript.ReplyState.Failed -> "Couldn't speak"
                }
                Text(
                    statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.state == MeetingTranscript.ReplyState.Failed) scheme.error else scheme.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@Composable
private fun QuickReplyStrip(
    callContext: MeetingReplies.CallContext,
    onSelect: (MeetingReplies.QuickReply) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val context = LocalContext.current
    val inspecting = androidx.compose.ui.platform.LocalInspectionMode.current
    val scheme = MaterialTheme.colorScheme
    val replies = remember(callContext, inspecting) {
        if (inspecting) MeetingReplies.forContext(callContext) else MeetingReplies.forContext(context, callContext)
    }
    val recordedIds = remember(callContext, replies, inspecting) {
        if (inspecting) emptySet()
        else replies.filter { MeetingReplies.isRecorded(context, it.id) }.map { it.id }.toSet()
    }
    LazyRow(
        modifier = modifier.fillMaxWidth().graphicsLayer { alpha = if (enabled) 1f else 0.45f },
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(replies, key = { it.id }) { reply ->
            val hasVoice = reply.id in recordedIds
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(if (hasVoice) scheme.secondaryContainer else scheme.surfaceContainerHigh)
                    .border(
                        1.dp,
                        if (hasVoice) scheme.secondary.copy(alpha = 0.35f) else scheme.outlineVariant.copy(alpha = 0.45f),
                        CircleShape,
                    )
                    .clickable(enabled = enabled, role = Role.Button) { onSelect(reply) }
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasVoice) {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    reply.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (hasVoice) scheme.onSecondaryContainer else scheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/** what they're saying, kept scrolled to the latest words */
@Composable
private fun Spoken(words: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(words, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Text(
        words,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                // lines running out of the space fade instead of being cut through
                val edge = (32.dp.toPx() / size.height).coerceAtMost(0.4f)
                val top = Color.Black.copy(alpha = if (scroll.canScrollBackward) 0f else 1f)
                val bottom = Color.Black.copy(alpha = if (scroll.canScrollForward) 0f else 1f)
                drawRect(Brush.verticalGradient(0f to top, edge to Color.Black, 1f - edge to Color.Black, 1f to bottom), blendMode = BlendMode.DstIn)
            }
            .verticalScroll(scroll)
            .animateContentSize(),
    )
}

@Composable
private fun Pulse(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(1f, 0.3f, infiniteRepeatable(tween(750, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "alpha")
    Box(
        Modifier.size(10.dp).graphicsLayer { this.alpha = if (active) alpha else 1f }.clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
    )
}

/** a living voice meter while there are no words yet */
@Composable
private fun VoiceBars(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "voice")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "phase")
    val color = MaterialTheme.colorScheme.primary
    Row(modifier.height(72.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(7) { bar ->
            val wave = kotlin.math.sin(2 * Math.PI * (phase + bar / 7.0)).toFloat()
            Box(
                Modifier.width(7.dp).fillMaxHeight(0.28f + 0.62f * (wave + 1f) / 2f).clip(RoundedCornerShape(4.dp))
                    .background(color.copy(alpha = 0.45f + 0.5f * (wave + 1f) / 2f)),
            )
        }
    }
}
