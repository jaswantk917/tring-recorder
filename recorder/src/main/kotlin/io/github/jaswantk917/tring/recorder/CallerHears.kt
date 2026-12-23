package io.github.jaswantk917.tring.recorder

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The words a screened or unanswered caller hears, each with a button to hear it as they will,
 * and a whole call played through: the greeting and its beep, the pause while they speak, the
 * thanks. Styled as a suite segmented card so it sits natively inside Tring++ Settings.
 */
@Composable
internal fun CallerHears(position: CardPosition = CardPosition.SINGLE) {
    val context = LocalContext.current
    val haptics = rememberSettingsHaptics()
    val feedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    var hello by remember { mutableStateOf(Greeting.helloText(context)) }
    var thanks by remember { mutableStateOf(Greeting.thanksText(context)) }
    var editing by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // which one is playing: "hello", "thanks" or "call"
    var playing by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun play(what: String) {
        job?.cancel()
        if (playing == what) {
            playing = null
            return
        }
        haptics.play(SettingsHaptic.Tap)
        playing = what
        job = scope.launch {
            try {
                when (what) {
                    "hello" -> Rehearsal.play(listOf(Greeting.hello(context)))
                    "thanks" -> Rehearsal.play(listOf(Greeting.thanks(context)))
                    // their few words would fill this pause
                    else -> Rehearsal.play(listOf(Greeting.hello(context), Greeting.thanks(context)), gapMs = 2_500)
                }
            } finally {
                if (playing == what) playing = null
            }
        }
    }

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
                        .background(if (playing != null || editing) scheme.primaryContainer else scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = if (playing != null || editing) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Text("What callers hear", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (!editing && !making) {
                    TextButton(onClick = {
                        haptics.play(SettingsHaptic.Tap)
                        job?.cancel()
                        playing = null
                        editing = true
                    }) {
                        Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Edit")
                    }
                }
            }

            AnimatedContent(editing, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "editing") { open ->
                if (open) {
                    var newHello by remember { mutableStateOf(hello) }
                    var newThanks by remember { mutableStateOf(thanks) }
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
                        if (failed) {
                            Text(
                                "The phone has no voice for that. Add one in text-to-speech settings, or write in Hindi or English.",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.error,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (newHello != Greeting.HELLO || newThanks != Greeting.THANKS) {
                                TextButton(onClick = { newHello = Greeting.HELLO; newThanks = Greeting.THANKS }) {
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
                                        val done = Greeting.change(context, newHello, newThanks)
                                        making = false
                                        if (done) {
                                            feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                                            hello = Greeting.helloText(context)
                                            thanks = Greeting.thanksText(context)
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
                        Line("First", hello, playing == "hello", RoundedCornerShape(18.dp, 18.dp, 4.dp, 4.dp)) { play("hello") }
                        Line("After their message", thanks, playing == "thanks", RoundedCornerShape(4.dp, 4.dp, 18.dp, 18.dp)) { play("thanks") }
                        FilledTonalButton(
                            onClick = { play("call") },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                        ) {
                            Icon(if (playing == "call") Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (playing == "call") "Stop" else "Hear a whole call")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Line(title: String, words: String, playing: Boolean, shape: RoundedCornerShape, onPlay: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerHigh)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = scheme.primary)
            Text(words, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
        }
        IconButton(onClick = onPlay) {
            Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Stop" else "Hear it")
        }
    }
}
