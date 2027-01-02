package io.github.jaswantk917.tring.recorder

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The words a screened, voicemail, or Tap & Talk caller hears — either spoken by the phone's
 * voice or recorded directly in your own voice — plus custom quick replies and voice clips
 * for every Tap & Talk reply.
 */
@Composable
internal fun CallerHears(
    position: CardPosition = CardPosition.SINGLE,
    mic: Boolean = true,
    askMic: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptics = rememberSettingsHaptics()
    val feedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    var refresh by remember { mutableIntStateOf(0) }
    var hello by remember(refresh) { mutableStateOf(Greeting.helloText(context)) }
    var thanks by remember(refresh) { mutableStateOf(Greeting.thanksText(context)) }
    var meeting by remember(refresh) { mutableStateOf(Greeting.meetingText(context)) }
    var editing by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var showQuickReplies by remember { mutableStateOf(false) }
    var editingReply by remember { mutableStateOf<MeetingReplies.QuickReply?>(null) }
    var addingReply by remember { mutableStateOf(false) }

    // which clip is playing: "hello", "thanks", "meeting", "call", or "reply:<id>"
    var playing by remember { mutableStateOf<String?>(null) }
    var playJob by remember { mutableStateOf<Job?>(null) }
    var previewSpeaker by remember { mutableStateOf<MeetingSpeaker?>(null) }

    // which prompt/reply is actively recording your own voice
    var recordingTarget by remember { mutableStateOf<String?>(null) }
    var recordError by remember { mutableStateOf<String?>(null) }
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            playJob?.cancel()
            recorder?.cancel()
            recorder = null
            previewSpeaker?.close()
            previewSpeaker = null
        }
    }

    fun play(what: String) {
        playJob?.cancel()
        if (playing == what) {
            playing = null
            return
        }
        haptics.play(SettingsHaptic.Tap)
        recordError = null
        playing = what
        playJob = scope.launch {
            try {
                when {
                    what == "hello" -> Rehearsal.play(listOf(Greeting.hello(context)))
                    what == "thanks" -> Rehearsal.play(listOf(Greeting.thanks(context)))
                    what == "meeting" -> Rehearsal.play(listOf(Greeting.meeting(context)))
                    what == "call" -> Rehearsal.play(listOf(Greeting.hello(context), Greeting.thanks(context)), gapMs = 2_500)
                    what.startsWith("reply:") -> {
                        val id = what.removePrefix("reply:")
                        if (MeetingReplies.isRecorded(context, id)) {
                            Rehearsal.play(listOf(MeetingReplies.recordedFile(context, id)))
                        } else {
                            val reply = MeetingReplies.byId(context, id) ?: return@launch
                            val speaker = previewSpeaker ?: MeetingSpeaker(context).also { previewSpeaker = it }
                            val clip = speaker.prepare(
                                text = reply.spoken,
                                quickReplyId = null,
                                lang = Screening.voiceLang(context),
                            )
                            if (clip != null && clip.pcm.isNotEmpty()) {
                                Rehearsal.playPcm(clip.pcm)
                            } else {
                                feedback.performHapticFeedback(HapticFeedbackType.Reject)
                                recordError = "Phone voice isn't available for this text — install a TTS voice or record your own."
                            }
                        }
                    }
                }
            } finally {
                if (playing == what) playing = null
            }
        }
    }

    fun cancelRecording() {
        recorder?.cancel()
        recorder = null
        recordingTarget = null
        recordError = null
    }

    fun finishRecording(target: String, raw: ShortArray) {
        recorder = null
        recordingTarget = null
        scope.launch {
            val saved = when {
                target == "hello" -> Greeting.saveRecording(context, Greeting.Kind.Hello, raw)
                target == "thanks" -> Greeting.saveRecording(context, Greeting.Kind.Thanks, raw)
                target == "meeting" -> Greeting.saveRecording(context, Greeting.Kind.Meeting, raw)
                target.startsWith("reply:") -> MeetingReplies.saveRecording(context, target.removePrefix("reply:"), raw)
                else -> false
            }
            if (saved) {
                feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                recordError = null
                refresh++
                play(target)
            } else {
                feedback.performHapticFeedback(HapticFeedbackType.Reject)
                recordError = "Didn't catch your voice — speak a bit closer and try again."
            }
        }
    }

    fun startRecording(target: String) {
        if (!mic) {
            askMic()
            return
        }
        playJob?.cancel()
        playing = null
        recorder?.cancel()
        recordError = null
        haptics.play(SettingsHaptic.ToggleOn)
        val rec = VoiceRecorder(
            onLimitReached = { raw ->
                scope.launch {
                    if (recordingTarget == target) finishRecording(target, raw)
                }
            },
        )
        if (rec.start()) {
            recorder = rec
            recordingTarget = target
        } else {
            recordError = "Couldn't open the microphone."
        }
    }

    fun stopAndSave() {
        val target = recordingTarget ?: return
        val rec = recorder ?: return
        val raw = rec.stop()
        finishRecording(target, raw)
    }

    fun revertToPhoneVoice(kind: Greeting.Kind) {
        playJob?.cancel()
        playing = null
        scope.launch {
            val ok = Greeting.usePhoneVoice(context, kind)
            if (ok) {
                feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                refresh++
            } else {
                feedback.performHapticFeedback(HapticFeedbackType.Reject)
                recordError = "Phone voice isn't available for this text — install a TTS voice or keep your recording."
            }
        }
    }

    val helloRecorded = remember(refresh) { Greeting.isRecorded(context, Greeting.Kind.Hello) }
    val thanksRecorded = remember(refresh) { Greeting.isRecorded(context, Greeting.Kind.Thanks) }
    val meetingRecorded = remember(refresh) { Greeting.isRecorded(context, Greeting.Kind.Meeting) }

    val quickReplies = remember(refresh) { MeetingReplies.all(context) }
    val recordedQuickCount = remember(refresh, quickReplies) { quickReplies.count { MeetingReplies.isRecorded(context, it.id) } }
    val hasEditedBuiltIns = remember(refresh) { MeetingReplies.hasEditedBuiltIns(context) }

    SettingsCard(position = position) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (playing != null || editing || recordingTarget != null) scheme.primaryContainer else scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = if (playing != null || editing || recordingTarget != null) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("What callers hear", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Phone voice or your own recording",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (!editing && !making && recordingTarget == null) {
                    TextButton(onClick = {
                        haptics.play(SettingsHaptic.Tap)
                        playJob?.cancel()
                        playing = null
                        editing = true
                    }) {
                        Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Edit")
                    }
                }
            }

            if (recordError != null) {
                Text(
                    recordError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            AnimatedContent(editing, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "editing") { open ->
                if (open) {
                    var newHello by remember { mutableStateOf(hello) }
                    var newThanks by remember { mutableStateOf(thanks) }
                    var newMeeting by remember { mutableStateOf(meeting) }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            newHello,
                            { newHello = it; failed = false },
                            label = { Text("First, with a beep after") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            newThanks,
                            { newThanks = it; failed = false },
                            label = { Text("After their message") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            newMeeting,
                            { newMeeting = it; failed = false },
                            label = { Text("Tap & Talk opener") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (failed) {
                            Text(
                                "The phone has no voice for that. Add one in text-to-speech settings, or write in Hindi or English.",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.error,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (newHello != Greeting.HELLO || newThanks != Greeting.THANKS || newMeeting != Greeting.MEETING) {
                                TextButton(onClick = {
                                    newHello = Greeting.HELLO
                                    newThanks = Greeting.THANKS
                                    newMeeting = Greeting.MEETING
                                }) {
                                    Text("Reset")
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { editing = false; failed = false }, enabled = !making) { Text("Cancel") }
                            FilledTonalButton(
                                enabled = !making,
                                onClick = {
                                    making = true
                                    scope.launch {
                                        val done = Greeting.change(context, newHello, newThanks, newMeeting)
                                        making = false
                                        if (done) {
                                            feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                                            refresh++
                                            editing = false
                                            play("call")
                                        } else {
                                            feedback.performHapticFeedback(HapticFeedbackType.Reject)
                                            failed = true
                                        }
                                    }
                                },
                            ) {
                                if (making) {
                                    LoadingIndicator(Modifier.size(22.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (making) "Making it" else "Save")
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PromptLine(
                            title = "First",
                            words = if (helloRecorded) "Your voice · ${formatSeconds(Greeting.recordedDurationMs(context, Greeting.Kind.Hello))} + beep" else hello,
                            recorded = helloRecorded,
                            playing = playing == "hello",
                            recording = recordingTarget == "hello",
                            recorder = recorder,
                            recordHint = "A beep is added automatically after your voice.",
                            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 4.dp),
                            onPlay = { play("hello") },
                            onRecord = { startRecording("hello") },
                            onStopSave = ::stopAndSave,
                            onCancelRecord = ::cancelRecording,
                            onUsePhoneVoice = { revertToPhoneVoice(Greeting.Kind.Hello) },
                        )
                        PromptLine(
                            title = "After their message",
                            words = if (thanksRecorded) "Your voice · ${formatSeconds(Greeting.recordedDurationMs(context, Greeting.Kind.Thanks))}" else thanks,
                            recorded = thanksRecorded,
                            playing = playing == "thanks",
                            recording = recordingTarget == "thanks",
                            recorder = recorder,
                            recordHint = "Played after they finish leaving a message.",
                            shape = RoundedCornerShape(4.dp),
                            onPlay = { play("thanks") },
                            onRecord = { startRecording("thanks") },
                            onStopSave = ::stopAndSave,
                            onCancelRecord = ::cancelRecording,
                            onUsePhoneVoice = { revertToPhoneVoice(Greeting.Kind.Thanks) },
                        )
                        PromptLine(
                            title = "Tap & Talk",
                            words = if (meetingRecorded) "Your voice · ${formatSeconds(Greeting.recordedDurationMs(context, Greeting.Kind.Meeting))}" else meeting,
                            recorded = meetingRecorded,
                            playing = playing == "meeting",
                            recording = recordingTarget == "meeting",
                            recorder = recorder,
                            recordHint = "Let callers know you can't talk right now and are replying by text.",
                            shape = RoundedCornerShape(4.dp, 4.dp, 18.dp, 18.dp),
                            onPlay = { play("meeting") },
                            onRecord = { startRecording("meeting") },
                            onStopSave = ::stopAndSave,
                            onCancelRecord = ::cancelRecording,
                            onUsePhoneVoice = { revertToPhoneVoice(Greeting.Kind.Meeting) },
                        )

                        FilledTonalButton(
                            onClick = { play("call") },
                            enabled = recordingTarget == null,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                        ) {
                            Icon(if (playing == "call") Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (playing == "call") "Stop" else "Hear a whole call")
                        }

                        // Expandable custom & built-in Tap & Talk quick replies (all recordable & playable)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(role = Role.Button) {
                                    haptics.play(SettingsHaptic.Tap)
                                    showQuickReplies = !showQuickReplies
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Mic, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (recordedQuickCount > 0) {
                                    "Tap & Talk quick replies ($recordedQuickCount/${quickReplies.size} in your voice)"
                                } else {
                                    "Tap & Talk quick replies (${quickReplies.size})"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = scheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                if (showQuickReplies) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        AnimatedVisibility(
                            visible = showQuickReplies,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            haptics.play(SettingsHaptic.Tap)
                                            playJob?.cancel()
                                            playing = null
                                            addingReply = true
                                        },
                                        enabled = recordingTarget == null,
                                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Add quick reply", maxLines = 1)
                                    }
                                    if (hasEditedBuiltIns) {
                                        TextButton(
                                            onClick = {
                                                haptics.play(SettingsHaptic.Tap)
                                                MeetingReplies.resetAllBuiltIns(context)
                                                refresh++
                                            },
                                            enabled = recordingTarget == null,
                                        ) {
                                            Text("Reset defaults", maxLines = 1)
                                        }
                                    }
                                }
                                quickReplies.forEachIndexed { index, reply ->
                                    val target = "reply:${reply.id}"
                                    val isRec = remember(refresh, reply.id) { MeetingReplies.isRecorded(context, reply.id) }
                                    val dur = remember(refresh, reply.id) { MeetingReplies.recordedDurationMs(context, reply.id) }
                                    val bucketLabel = remember(reply.contexts) { MeetingReplies.ContextBucket.from(reply.contexts).label }
                                    val rowShape = when {
                                        quickReplies.size == 1 -> RoundedCornerShape(16.dp)
                                        index == 0 -> RoundedCornerShape(16.dp, 16.dp, 4.dp, 4.dp)
                                        index == quickReplies.lastIndex -> RoundedCornerShape(4.dp, 4.dp, 16.dp, 16.dp)
                                        else -> RoundedCornerShape(4.dp)
                                    }
                                    PromptLine(
                                        title = reply.label,
                                        words = if (isRec) "Your voice · ${formatSeconds(dur)}" else reply.spoken,
                                        badge = bucketLabel,
                                        recorded = isRec,
                                        playing = playing == target,
                                        canPlay = true,
                                        recording = recordingTarget == target,
                                        recorder = recorder,
                                        recordHint = "Say: \"${reply.spoken}\"",
                                        shape = rowShape,
                                        onEdit = if (recordingTarget == null) {
                                            {
                                                haptics.play(SettingsHaptic.Tap)
                                                playJob?.cancel()
                                                playing = null
                                                editingReply = reply
                                            }
                                        } else {
                                            null
                                        },
                                        onPlay = { play(target) },
                                        onRecord = { startRecording(target) },
                                        onStopSave = ::stopAndSave,
                                        onCancelRecord = ::cancelRecording,
                                        onUsePhoneVoice = {
                                            playJob?.cancel()
                                            playing = null
                                            scope.launch {
                                                MeetingReplies.clearRecording(context, reply.id)
                                                feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                                                refresh++
                                            }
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

    if (addingReply || editingReply != null) {
        val current = editingReply
        val isEditedBuiltIn = remember(current, refresh) {
            current != null && !current.custom && MeetingReplies.isEditedBuiltIn(context, current.id)
        }
        QuickReplyEditorDialog(
            initial = current,
            isEditedBuiltIn = isEditedBuiltIn,
            onSave = { label, spoken, bucket ->
                val ok = if (current == null) {
                    MeetingReplies.addCustom(context, label, spoken, bucket.contexts) != null
                } else {
                    MeetingReplies.update(context, current.id, label, spoken, bucket.contexts)
                }
                if (ok) {
                    feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    refresh++
                }
                addingReply = false
                editingReply = null
            },
            onDelete = if (current?.custom == true) {
                {
                    if (playing == "reply:${current.id}") {
                        playJob?.cancel()
                        playing = null
                    }
                    MeetingReplies.deleteCustom(context, current.id)
                    feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    refresh++
                    editingReply = null
                }
            } else {
                null
            },
            onReset = if (isEditedBuiltIn && current != null) {
                {
                    MeetingReplies.resetBuiltIn(context, current.id)
                    feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    refresh++
                    editingReply = null
                }
            } else {
                null
            },
            onDismiss = {
                addingReply = false
                editingReply = null
            },
        )
    }
}

@Composable
private fun QuickReplyEditorDialog(
    initial: MeetingReplies.QuickReply?,
    isEditedBuiltIn: Boolean,
    onSave: (label: String, spoken: String, bucket: MeetingReplies.ContextBucket) -> Unit,
    onDelete: (() -> Unit)?,
    onReset: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var spoken by remember(initial) { mutableStateOf(initial?.spoken.orEmpty()) }
    var bucket by remember(initial) {
        mutableStateOf(
            initial?.let { MeetingReplies.ContextBucket.from(it.contexts) } ?: MeetingReplies.ContextBucket.General,
        )
    }
    val canSave = label.isNotBlank() && spoken.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New quick reply" else "Edit quick reply") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Chip label") },
                    placeholder = { Text("e.g. At reception") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = spoken,
                    onValueChange = { spoken = it },
                    label = { Text("What callers hear") },
                    placeholder = { Text("Please leave it at reception, thank you.") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Show during",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                ChoiceGroup(
                    options = MeetingReplies.ContextBucket.entries,
                    selected = bucket,
                    label = { it.label },
                    onSelect = { bucket = it },
                    proportionalWeights = true,
                )
                if (onDelete != null || (isEditedBuiltIn && onReset != null)) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.Start,
                    ) {
                        if (onDelete != null) {
                            TextButton(
                                onClick = onDelete,
                                colors = ButtonDefaults.textButtonColors(contentColor = scheme.error),
                            ) { Text("Delete") }
                        }
                        if (isEditedBuiltIn && onReset != null) {
                            TextButton(onClick = onReset) { Text("Reset default") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            FilledTonalButton(
                enabled = canSave,
                onClick = { onSave(label, spoken, bucket) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun PromptLine(
    title: String,
    words: String,
    recorded: Boolean,
    playing: Boolean,
    recording: Boolean,
    recorder: VoiceRecorder?,
    recordHint: String,
    shape: RoundedCornerShape,
    onPlay: () -> Unit,
    onRecord: () -> Unit,
    onStopSave: () -> Unit,
    onCancelRecord: () -> Unit,
    onUsePhoneVoice: () -> Unit,
    badge: String? = null,
    onEdit: (() -> Unit)? = null,
    canPlay: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (recording) scheme.errorContainer.copy(alpha = 0.28f) else scheme.surfaceContainerHigh)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .then(
                        if (onEdit != null && !recording) {
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button, onClick = onEdit)
                                .padding(end = 4.dp)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (onEdit != null && !recording) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Rounded.Edit,
                            contentDescription = "Edit $title",
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    if (badge != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(scheme.surfaceContainerHighest)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    if (recorded) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Your voice",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(scheme.secondaryContainer)
                                .padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(words, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
            }
            if (!recording) {
                if (recorded) {
                    IconButton(onClick = onUsePhoneVoice) {
                        Icon(
                            Icons.Rounded.Replay,
                            contentDescription = "Use phone voice",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                IconButton(onClick = onRecord) {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = if (recorded) "Re-record voice" else "Record your voice",
                        tint = if (recorded) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (canPlay) {
                    IconButton(onClick = onPlay) {
                        Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Stop" else "Hear it")
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = recording && recorder != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            if (recorder != null) {
                InlineVoiceRecorder(
                    recorder = recorder,
                    hint = recordHint,
                    onCancel = onCancelRecord,
                    onSave = onStopSave,
                )
            }
        }
    }
}

@Composable
private fun InlineVoiceRecorder(
    recorder: VoiceRecorder,
    hint: String,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val level by recorder.level.collectAsState()
    val elapsedMs by recorder.elapsedMs.collectAsState()
    val pulse by rememberInfiniteTransition(label = "rec-dot").animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "rec-dot-alpha",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, end = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .graphicsLayer { alpha = pulse }
                    .clip(CircleShape)
                    .background(Color(0xFFD93025)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Recording · ${formatSeconds(elapsedMs)}",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            // Live loudness bars reacting directly to the mic level
            Row(
                Modifier.height(22.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val weights = remember { listOf(0.45f, 0.72f, 1f, 0.86f, 0.62f, 0.92f, 0.52f) }
                weights.forEach { w ->
                    val frac = (0.18f + 0.82f * level * w).coerceIn(0.18f, 1f)
                    Box(
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight(frac)
                            .clip(RoundedCornerShape(2.dp))
                            .background(scheme.primary),
                    )
                }
            }
        }
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            Spacer(Modifier.width(6.dp))
            FilledTonalButton(onClick = onSave) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop & save")
            }
        }
    }
}

private fun formatSeconds(ms: Long): String {
    val s = ((ms + 500L) / 1_000L).coerceAtLeast(1L)
    return if (s >= 60L) "%d:%02d".format(s / 60L, s % 60L) else "${s}s"
}
