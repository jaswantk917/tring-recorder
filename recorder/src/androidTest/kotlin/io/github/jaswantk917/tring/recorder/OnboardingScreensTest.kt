package io.github.jaswantk917.tring.recorder

import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class OnboardingScreensTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun snap(name: String) {
        rule.mainClock.advanceTimeBy(400)
        Thread.sleep(250)
        val dir = File(rule.activity.getExternalFilesDir(null), "screens").apply { mkdirs() }
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(dir, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertClearOfNavBar(text: String) {
        val density = rule.activity.resources.displayMetrics.density
        val rootBottom = rule.onRoot().getUnclippedBoundsInRoot().bottom
        val bar = (rule.activity.window.decorView.rootWindowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom / density).dp
        val bottom = rule.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot().bottom
        assertTrue("$text bottom ($bottom) clipped by nav bar ($rootBottom - $bar)", bottom <= rootBottom - bar + 1.dp)
    }

    @Test
    fun altStoreFourStepOnboardingWithTringInstallLinks() {
        rule.runOnUiThread {
            rule.activity.setShowWhenLocked(true)
            rule.activity.setTurnScreenOn(true)
            rule.activity.enableEdgeToEdge()
        }
        rule.mainClock.autoAdvance = false
        val freshState = RecorderOnboardingState(
            tringInstalled = false,
            micGranted = false,
            notificationsGranted = false,
            contactsGranted = false,
            accessibilityOn = false,
            shizukuInstalled = false,
            shizukuStatus = Shell.Status.NotRunning,
        )
        rule.setContent {
            RecorderTheme {
                RecorderOnboarding(
                    resumed = 0,
                    onAskPermission = {},
                    onDone = {},
                    stateOverride = freshState,
                )
            }
        }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Welcome to Tring++").assertIsDisplayed()
        assertClearOfNavBar("Get started")
        snap("tringpp-onboard-1-welcome")

        rule.onNodeWithText("Get started").performClick()
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Requires Tring").assertIsDisplayed()
        rule.onNodeWithText("Install Tring on Google Play").assertIsDisplayed()
        rule.onNodeWithText("GitHub APK").assertIsDisplayed()
        assertClearOfNavBar("Skip for now")
        snap("tringpp-onboard-2-install-tring")

        rule.onNodeWithText("Skip for now").performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("Turn on call recording").assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        snap("tringpp-onboard-3-recording")
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText("Accessibility greyed out?").performScrollTo().assertIsDisplayed()
        assertClearOfNavBar("Set up later")
        rule.mainClock.autoAdvance = false
        snap("tringpp-onboard-3-recording-scroll")

        rule.onNodeWithText("Set up later").performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("Unlock AI call assist").assertIsDisplayed()
        assertClearOfNavBar("Finish (set up Shizuku later)")
        rule.mainClock.autoAdvance = false
        snap("tringpp-onboard-4-shizuku")
    }

    @Test
    fun darkModeWhenTringIsAlreadyInstalled() {
        rule.runOnUiThread {
            rule.activity.setShowWhenLocked(true)
            rule.activity.setTurnScreenOn(true)
            rule.activity.enableEdgeToEdge()
        }
        rule.mainClock.autoAdvance = false
        val installedState = RecorderOnboardingState(
            tringInstalled = true,
            micGranted = true,
            notificationsGranted = true,
            contactsGranted = true,
            accessibilityOn = true,
            shizukuInstalled = true,
            shizukuStatus = Shell.Status.Ready,
        )
        rule.setContent {
            val darkConfig = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
            CompositionLocalProvider(LocalConfiguration provides darkConfig) {
                RecorderTheme {
                    RecorderOnboarding(
                        resumed = 0,
                        onAskPermission = {},
                        onDone = {},
                        initialStep = 1,
                        stateOverride = installedState,
                    )
                }
            }
        }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Tring is connected").assertIsDisplayed()
        assertClearOfNavBar("Continue")
        snap("tringpp-onboard-2-connected-dark")
    }
}
