package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HoldClassifierTest {
    private val classifier: HoldClassifier by lazy {
        val bin = File("src/main/assets/hold/classifier.bin")
        bin.inputStream().use(HoldClassifier::fromStream)
    }

    @Test
    fun distinguishesIndianHoldLoopsFromLiveHumansAcrossLanguages() {
        val automated = listOf(
            "Your call is important to us, please stay on the line.",
            "All our executives are currently busy. Estimated wait time is five minutes.",
            "Welcome to Airtel customer care. For Hindi press 1, for English press 2.",
            "हमारे सभी ग्राहक सेवा प्रतिनिधि अभी व्यस्त हैं, कृपया प्रतीक्षा करें।",
            "कृपया लाइन पर बने रहें, आपकी कॉल कतार में है।",
            "Aapki call queue mein hai, kripya thodi der intezar karein.",
        )
        for (line in automated) {
            val d = classifier.classify(line)
            assertEquals("expected HoldLoop for \"$line\" (p=${d.humanProb})", HoldClassifier.Kind.HoldLoop, d.kind)
        }

        val humans = listOf(
            "Hello? Can you hear me?",
            "Good afternoon, thank you for calling HDFC Bank, my name is Priya, how may I help you?",
            "Sorry for the long wait sir, tell me what issue you are facing.",
            "नमस्ते, मैं राहुल बोल रहा हूँ, बताइए कैसे मदद कर सकता हूँ?",
            "जी बोलिए सर, आवाज आ रही है?",
            "Haan ji boliye, kya problem aa rahi hai?",
        )
        for (line in humans) {
            val d = classifier.classify(line)
            assertEquals("expected Human for \"$line\" (p=${d.humanProb})", HoldClassifier.Kind.Human, d.kind)
        }
    }

    @Test
    fun repeatedUtteranceIsCaughtRegardlessOfWording() {
        val weirdCompanyPrompt = "Hi friend, awesome deals await you on our super club portal today"
        val d = classifier.classify(weirdCompanyPrompt, priorUtterances = listOf(weirdCompanyPrompt))
        assertEquals(HoldClassifier.Kind.RepeatedLoop, d.kind)
        assertTrue(d.humanProb < 0.1f)
    }
}
