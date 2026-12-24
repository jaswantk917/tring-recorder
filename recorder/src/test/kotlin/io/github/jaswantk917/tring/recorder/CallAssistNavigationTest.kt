package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CallAssistNavigationTest {
    @Test
    fun classifiesActionsInEnglishAndHindi() {
        assertEquals(IvrParser.Action.Agent, IvrParser.classifyAction("Talk to agent"))
        assertEquals(IvrParser.Action.Agent, IvrParser.classifyAction("Speak to customer care executive"))
        assertEquals(IvrParser.Action.Agent, IvrParser.classifyAction("प्रतिनिधि से बात"))
        assertEquals(IvrParser.Action.Back, IvrParser.classifyAction("Previous menu"))
        assertEquals(IvrParser.Action.Back, IvrParser.classifyAction("पिछले मेनू"))
        assertEquals(IvrParser.Action.Main, IvrParser.classifyAction("Main menu"))
        assertEquals(IvrParser.Action.Main, IvrParser.classifyAction("मुख्य मेन्यू"))
        assertEquals(IvrParser.Action.Repeat, IvrParser.classifyAction("Repeat menu"))
        assertEquals(IvrParser.Action.Repeat, IvrParser.classifyAction("दोबारा सुनें"))
        assertEquals(IvrParser.Action.Sub, IvrParser.classifyAction("Credit cards"))
    }

    @Test
    fun stepPathHandlesSubmenusBackMainRepeatAgentAndPinInput() {
        // Descend root -> 1 -> 2
        val s1 = CallAssist.stepPath("", '1', IvrParser.Action.Sub, awaitingInput = false, rapidTyping = false)
        assertEquals("1", s1.path)
        assertTrue(s1.movedLevel)

        val s2 = CallAssist.stepPath(s1.path, '2', IvrParser.Action.Sub, awaitingInput = false, rapidTyping = false)
        assertEquals("12", s2.path)
        assertTrue(s2.movedLevel)

        // Repeat stays on same path but clears transcript cursor
        val rep = CallAssist.stepPath(s2.path, '#', IvrParser.Action.Repeat, awaitingInput = false, rapidTyping = false)
        assertEquals("12", rep.path)
        assertFalse(rep.movedLevel)
        assertTrue(rep.clearCursor)

        // Back pops one level ("12" -> "1")
        val back = CallAssist.stepPath(s2.path, '*', IvrParser.Action.Back, awaitingInput = false, rapidTyping = false)
        assertEquals("1", back.path)
        assertTrue(back.movedLevel)

        // Main resets to root ""
        val main = CallAssist.stepPath("123", '8', IvrParser.Action.Main, awaitingInput = false, rapidTyping = false)
        assertEquals("", main.path)
        assertTrue(main.movedLevel)

        // Agent does not descend into a bogus submenu path
        val agent = CallAssist.stepPath("12", '9', IvrParser.Action.Agent, awaitingInput = false, rapidTyping = false)
        assertEquals("12", agent.path)
        assertFalse(agent.movedLevel)

        // Typing a 4-digit PIN while awaitingInput=true does not pollute path
        val pinDigit = CallAssist.stepPath("12", '4', action = null, awaitingInput = true, rapidTyping = false)
        assertEquals("12", pinDigit.path)
        assertFalse(pinDigit.movedLevel)
        assertTrue(pinDigit.awaitingInput)

        // Rapid unknown keypad typing pauses path descent
        val rapid = CallAssist.stepPath("12", '7', action = null, awaitingInput = false, rapidTyping = true)
        assertEquals("12", rapid.path)
        assertFalse(rapid.movedLevel)
        assertTrue(rapid.awaitingInput)
    }

    @Test
    fun detectsNumericInputPromptsAndResetsWhenMenuResumes() {
        assertTrue(IvrParser.isNumericInputPrompt("Please enter your 16 digit debit card number followed by hash"))
        assertTrue(IvrParser.isNumericInputPrompt("कृपया अपना 4 अंकों का पिन दर्ज करें"))
        assertTrue(IvrParser.isNumericInputPrompt("Please key in your customer ID"))
        assertFalse(IvrParser.isNumericInputPrompt("Press 1 for English, Press 2 for Hindi"))
        // Resumes menu after prompt
        assertFalse(
            IvrParser.isNumericInputPrompt(
                "Please enter your account number. Thank you. Press 1 for balance, press 2 for mini statement.",
            ),
        )
    }

    @Test
    fun extractsBrandHintAndSanitizesPiiDigits() {
        assertEquals("HDFC Bank", IvrParser.extractBrandHint("Welcome to HDFC Bank phone banking. For English press 1."))
        assertEquals("IndiGo", IvrParser.extractBrandHint("Thank you for calling IndiGo customer care."))
        assertEquals("Airtel", IvrParser.extractBrandHint("Airtel mein aapka swagat hai"))
        assertNull(IvrParser.extractBrandHint("Your balance is 123456 rupees"))

        assertEquals("Account ending", IvrParser.sanitizeLabel("Account ending 4589"))
        assertEquals("Balance check", IvrParser.sanitizeLabel("Balance check 9876543210"))
    }

    @Test
    fun normalizesIndianHelplineNumbersWithoutChoppingTollFreePrefix() {
        assertEquals("18002026161", IvrParser.normalizeNumber("+91 1800 202 6161"))
        assertEquals("18002026161", IvrParser.normalizeNumber("01800-202-6161"))
        assertEquals("18001080", IvrParser.normalizeNumber("1800 1080"))
        assertEquals("18001080", IvrParser.normalizeNumber("+91 1800 1080"))
        assertEquals("139", IvrParser.normalizeNumber("139"))
        assertEquals("1947", IvrParser.normalizeNumber("1947"))
        assertEquals("1246173838", IvrParser.normalizeNumber("0124-6173838"))
        assertNull(IvrParser.normalizeNumber("12"))
    }

    @Test
    fun cachePersistsActionsBrandAndShortcodes() {
        val tmp = File.createTempFile("ivr-nav-cache", ".json").apply { delete(); deleteOnExit() }
        val cache = IvrCache(tmp)
        cache.save(
            "139",
            "1",
            listOf(
                IvrParser.Option('1', "PNR status", action = IvrParser.Action.Sub),
                IvrParser.Option('*', "Previous menu", action = IvrParser.Action.Back),
                IvrParser.Option('9', "Talk to agent", action = IvrParser.Action.Agent),
            ),
            brand = "IRCTC",
        )

        val loaded = cache.lookup("139", "1")
        assertEquals(listOf('1', '*', '9'), loaded.map { it.digit })
        assertEquals(
            listOf(IvrParser.Action.Sub, IvrParser.Action.Back, IvrParser.Action.Agent),
            loaded.map { it.action },
        )
        assertEquals("IRCTC", cache.brandOf("139"))
        assertEquals(1, cache.snapshot("139").size)
    }
}
