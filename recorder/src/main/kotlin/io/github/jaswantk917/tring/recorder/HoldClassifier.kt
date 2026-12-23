package io.github.jaswantk917.tring.recorder

import android.content.Context
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Tiny (~4 KB) multilingual (English / Hindi / Hinglish) classifier for Hold for Me.
 * Tells recorded hold loops & IVR announcements (0.0) apart from a live human picking up (1.0),
 * in under 0.1 ms, completely offline and safe while the phone is locked or in the background.
 *
 * Weights are trained by recorder/tools/train_hold_classifier.py and bundled in assets/hold/classifier.bin.
 */
class HoldClassifier private constructor(
    private val buckets: Int,
    private val bias: Float,
    private val scale: Float,
    private val weights: ByteArray,
) {
    enum class Kind { HoldLoop, RepeatedLoop, Human, Uncertain }

    data class Decision(val kind: Kind, val humanProb: Float, val reason: String)

    /** probability in 0..1 that [text] was spoken by a live human agent rather than a recording */
    fun score(text: String): Float {
        val feats = extractFeatures(text, buckets)
        if (feats.isEmpty()) return 0.5f
        var z = bias.toDouble()
        for ((idx, value) in feats) {
            z += (weights[idx].toInt() * scale) * value
        }
        return sigmoid(z).toFloat()
    }

    /**
     * Decides whether a spoken segment during hold is a live human or a recorded loop.
     * Repetition against anything heard earlier in the same hold overrides the text score,
     * catching any company's unique recorded message automatically.
     */
    fun classify(text: String, priorUtterances: List<String> = emptyList()): Decision {
        val norm = normalize(text)
        if (norm.isBlank()) return Decision(Kind.Uncertain, 0.5f, "Too quiet to make out")
        if (isRepeated(norm, priorUtterances)) {
            return Decision(Kind.RepeatedLoop, 0.02f, "Repeated hold message")
        }
        val p = score(text)
        return when {
            p >= HUMAN_THRESHOLD -> Decision(Kind.Human, p, "Sounds like a live person")
            p <= HOLD_THRESHOLD -> Decision(Kind.HoldLoop, p, "Recorded hold message")
            else -> Decision(Kind.Uncertain, p, "Not sure — staying alert")
        }
    }

    companion object {
        const val ASSET_PATH = "hold/classifier.bin"
        private const val MAGIC = "HLD1"
        private const val HUMAN_THRESHOLD = 0.55f
        private const val HOLD_THRESHOLD = 0.35f
        private const val REPEAT_MIN_WORDS = 4
        private const val REPEAT_JACCARD = 0.55f

        fun load(context: Context): HoldClassifier =
            context.assets.open(ASSET_PATH).use(::fromStream)

        fun fromStream(input: InputStream): HoldClassifier {
            val bytes = input.readBytes()
            require(bytes.size >= 16) { "classifier binary too short" }
            val magic = String(bytes, 0, 4, Charsets.US_ASCII)
            require(magic == MAGIC) { "unexpected classifier header: $magic" }
            val header = ByteBuffer.wrap(bytes, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
            val buckets = header.int
            val bias = header.float
            val scale = header.float
            require(bytes.size >= 16 + buckets) { "truncated classifier weights" }
            val weights = bytes.copyOfRange(16, 16 + buckets)
            return HoldClassifier(buckets, bias, scale, weights)
        }

        internal fun normalize(text: String): String {
            val sb = StringBuilder(text.length)
            var prevSpace = true
            for (ch in text.lowercase()) {
                if (ch.isLetterOrDigit()) {
                    sb.append(ch)
                    prevSpace = false
                } else if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            }
            return sb.toString().trim()
        }

        /** true when [norm] repeats an earlier hold message (word + trigram overlap >= 0.55) */
        internal fun isRepeated(norm: String, priorUtterances: List<String>): Boolean {
            val words = norm.split(' ').filter { it.isNotEmpty() }
            if (words.size < REPEAT_MIN_WORDS) return false
            val currentSet = shingles(words)
            for (prev in priorUtterances) {
                val pWords = normalize(prev).split(' ').filter { it.isNotEmpty() }
                if (pWords.size < REPEAT_MIN_WORDS) continue
                val prevSet = shingles(pWords)
                val inter = currentSet.count { it in prevSet }
                val union = currentSet.size + prevSet.size - inter
                if (union > 0 && inter.toFloat() / union >= REPEAT_JACCARD) return true
            }
            return false
        }

        private fun shingles(words: List<String>): Set<String> {
            val out = HashSet<String>(words.size * 2)
            out.addAll(words)
            for (i in 0 until words.size - 1) out.add("${words[i]}_${words[i + 1]}")
            return out
        }

        private fun extractFeatures(text: String, buckets: Int): Map<Int, Float> {
            val norm = normalize(text)
            if (norm.isEmpty()) return emptyMap()
            val tokens = norm.split(' ')
            val counts = HashMap<Int, Float>(tokens.size * 6)
            fun add(key: String, w: Float) {
                val idx = (fnv1a32(key.toByteArray(Charsets.UTF_8)) and 0x7fffffff) % buckets
                counts[idx] = (counts[idx] ?: 0f) + w
            }
            for (i in tokens.indices) {
                val tok = tokens[i]
                add("w:$tok", 1.4f)
                if (i + 1 < tokens.size) add("b:${tok}_${tokens[i + 1]}", 1.6f)
                val padded = "^$tok$"
                val n = padded.length
                if (n >= 3) {
                    for (k in 0..n - 3) add("c:${padded.substring(k, k + 3)}", 0.5f)
                }
                if (n >= 4) {
                    for (k in 0..n - 4) add("c:${padded.substring(k, k + 4)}", 0.6f)
                }
            }
            var sumSq = 0.0
            for (v in counts.values) sumSq += v * v
            val norm2 = sqrt(sumSq).toFloat()
            if (norm2 > 0f) {
                val entries = counts.entries.iterator()
                while (entries.hasNext()) {
                    val e = entries.next()
                    e.setValue(e.value / norm2)
                }
            }
            return counts
        }

        private fun fnv1a32(bytes: ByteArray): Int {
            var h = 0x811c9dc5.toInt()
            for (b in bytes) {
                h = h xor (b.toInt() and 0xff)
                h *= 0x01000193
            }
            return h
        }

        private fun sigmoid(z: Double): Double =
            if (z >= 0.0) 1.0 / (1.0 + exp(-z)) else exp(z).let { it / (1.0 + it) }
    }
}
