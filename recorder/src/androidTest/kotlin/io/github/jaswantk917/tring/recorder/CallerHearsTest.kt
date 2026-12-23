package io.github.jaswantk917.tring.recorder

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import java.io.File

/** The words callers hear: both shown with a way to hear them, a whole call to play, and an editor. */
class CallerHearsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theWordsShowAndOpenForEditing() {
        rule.runOnUiThread { rule.activity.setShowWhenLocked(true); rule.activity.setTurnScreenOn(true) }
        rule.setContent { RecorderTheme { Box(Modifier.padding(20.dp)) { CallerHears() } } }
        rule.onNodeWithText("What callers hear").assertIsDisplayed()
        rule.onNodeWithText(Greeting.HELLO).assertIsDisplayed()
        rule.onNodeWithText(Greeting.THANKS).assertIsDisplayed()
        rule.onNodeWithText("Hear a whole call").assertIsDisplayed()
        snap("caller-hears")
        rule.onNodeWithText("Edit").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("First, with a beep after").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsDisplayed()
        snap("caller-hears-editing")
    }

    private fun snap(name: String) {
        val dir = File(rule.activity.getExternalFilesDir(null), "screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
