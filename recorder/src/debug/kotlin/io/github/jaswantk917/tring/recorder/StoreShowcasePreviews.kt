package io.github.jaswantk917.tring.recorder

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

private const val PHONE_SPEC = "spec:width=412dp,height=800dp,dpi=420"

private object RecorderPreviewFixtures {
    const val minute = 60_000L
    const val hour = 60 * minute
    val clock = System.currentTimeMillis() / (15 * minute) * (15 * minute)
    val ranchoLength = 6 * minute + 52_000

    val calls: List<Recording> = listOf(
        Recording(910_001, Uri.EMPTY, "Rancho", clock - 3 * hour - 38 * minute + 4_000, ranchoLength),
        Recording(910_002, Uri.EMPTY, "Simran", clock - 5 * hour - 12 * minute, 10 * minute + 10_000),
        Recording(910_003, Uri.EMPTY, "+91 90000 41234", clock - 2 * hour - 6 * minute, 48_000),
        Recording(910_004, Uri.EMPTY, "Anjali", clock - 2 * 24 * hour - 47 * minute, 5 * minute),
    ).sortedByDescending { it.at }

    fun seededNotes(context: android.content.Context): Notes {
        val root = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "tring-pp-preview-notes").apply { mkdirs() }
        val notes = Notes(context, root)
        notes.saveTranscript(
            910_001,
            listOf(
                Line(false, 0, "हाँ बोलो रैंचो, सुबह सुबह क्या हुआ?"),
                Line(true, 5_000, "अरे राजू, कल लैब सात बजे खोलनी है, नया प्रोजेक्ट डेमो देना है।"),
                Line(false, 13_000, "सात बजे? ठीक है, मैं पहुँच जाऊँगा। फरहान को भी बोल दूँ?"),
                Line(true, 21_000, "हाँ, उसको बोलना कैमरा लेकर आए। और स्लाइड्स साथ लाना, कल आखिरी रिव्यू है।"),
                Line(false, 34_000, "सब तैयार हो जाएगा यार, तुम टेंशन मत लो। ऑल इज़ वेल!"),
                Line(true, 47_000, "और सुनो, फ़ोन उठाया करो। तीन बार लगाया तब जाके उठाया।"),
                Line(false, 63_000, "हाँ हाँ, अब से पहली घंटी पे उठाऊँगा।"),
                Line(true, 71_000, "चलो ठीक है, कल सुबह मिलते हैं।"),
            ),
        )
        val lengths = listOf(4_200, 7_100, 6_400, 11_800, 5_300, 14_600, 3_900, 9_200)
        val turns = ArrayList<Turn>()
        var at = 0
        while (at < ranchoLength) {
            val len = lengths[turns.size % lengths.size]
            turns += Turn(at, minOf(at + len, ranchoLength.toInt()), them = turns.size % 2 == 1)
            at += len + 600
        }
        Turns.write(turns, notes.turnsFile(910_001))
        notes.saveSummary(910_001, "• Lab opens at 7 tomorrow for the demo.\n• Ask Farhan to bring his camera.\n• Bring slides for the final review.")
        notes.saveSummary(910_002, "• Train at 9:15 pm, platform 4.\n• Simran will wait at gate 2.\n• Don't be late.")
        notes.saveSummary(910_003, "• A parcel for Munna, waiting at the gate.")
        notes.saveSummary(910_004, "• Basketball match on Sunday.\n• Anjali needs a lift.")
        notes.saveLately(
            "• Lab opens at 7 tomorrow for the demo.\n• Simran's train leaves at 9:15 from platform 4.\n• Anjali's match is on Sunday.",
            calls.maxOf { it.at },
        )
        return notes
    }
}

@Preview(name = "01_welcome", device = PHONE_SPEC, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun Store01Welcome() {
    RecorderTheme(paletteOverride = RecorderPalette.Coral, darkModeOverride = DarkMode.DARK) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(top = 34.dp)) {
            RecorderOnboarding(
                resumed = 0,
                onAskPermission = {},
                onDone = {},
                initialStep = 0,
                stateOverride = RecorderOnboardingState(
                    tringInstalled = true,
                    micGranted = false,
                    notificationsGranted = false,
                    contactsGranted = false,
                    accessibilityOn = false,
                    shizukuInstalled = false,
                    shizukuStatus = Shell.Status.NotRunning,
                ),
            )
        }
    }
}

@Preview(name = "02_calls", device = PHONE_SPEC, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun Store02Calls() {
    val context = LocalContext.current
    val notes = remember { RecorderPreviewFixtures.seededNotes(context) }
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }
    val processor = remember { Processor(notes, Transcriber(context), Summarizer(), scope) }
    RecorderTheme(paletteOverride = RecorderPalette.Tring, darkModeOverride = DarkMode.DARK) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(top = 34.dp)) {
            RecorderApp(
                recordings = RecorderPreviewFixtures.calls.take(3),
                setupDone = true,
                update = null,
                open = null,
                notes = notes,
                processor = processor,
                onOpen = {},
                onSetup = {},
                onUpdate = {},
                onShare = {},
                onDelete = {},
            )
        }
    }
}

@Preview(name = "03_call_transcript", device = PHONE_SPEC, showBackground = true)
@Composable
fun Store03CallTranscript() {
    val context = LocalContext.current
    val notes = remember { RecorderPreviewFixtures.seededNotes(context) }
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }
    val processor = remember { Processor(notes, Transcriber(context), Summarizer(), scope) }
    RecorderTheme(paletteOverride = RecorderPalette.Tring, darkModeOverride = DarkMode.LIGHT) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(top = 34.dp)) {
            RecorderApp(
                recordings = RecorderPreviewFixtures.calls,
                setupDone = true,
                update = null,
                open = 910_001,
                notes = notes,
                processor = processor,
                onOpen = {},
                onSetup = {},
                onUpdate = {},
                onShare = {},
                onDelete = {},
            )
        }
    }
}

@Preview(name = "04_screening", device = PHONE_SPEC, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun Store04Screening() {
    val live = remember {
        Screening.Live(
            who = "+91 90000 41234",
            stage = Screening.Stage.Listening,
            words = "नमस्ते, मैं सर्किट बोल रहा हूँ। मुन्ना भाई का पार्सल लेकर आपके गेट पर खड़ा हूँ।",
        )
    }
    RecorderTheme(paletteOverride = RecorderPalette.Tring, darkModeOverride = DarkMode.DARK) {
        ScreenPage(live = live, onPickUp = {}, onHangUp = {}, topPadding = 34.dp)
    }
}

@Preview(name = "05_screening_rings", device = PHONE_SPEC, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun Store05ScreeningRings() {
    val live = remember {
        Screening.Live(
            who = "+91 90000 41234",
            stage = Screening.Stage.Ringing,
            reason = "Sounds like a delivery",
            words = "नमस्ते, मैं सर्किट बोल रहा हूँ। मुन्ना भाई का पार्सल लेकर आपके गेट पर खड़ा हूँ।",
        )
    }
    RecorderTheme(paletteOverride = RecorderPalette.Ember, darkModeOverride = DarkMode.DARK) {
        ScreenPage(live = live, onPickUp = {}, onHangUp = {}, topPadding = 34.dp)
    }
}
