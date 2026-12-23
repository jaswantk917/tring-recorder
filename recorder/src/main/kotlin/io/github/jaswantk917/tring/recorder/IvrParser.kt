package io.github.jaswantk917.tring.recorder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Instant streaming parser that turns live IVR speech transcripts (English, Hindi, Hinglish) into
 * tappable DTMF options as each option is spoken — works even on unpunctuated on-device STT streams.
 */
object IvrParser {
    data class Option(val digit: Char, val label: String, val cached: Boolean = false)

    private val WORD_TO_DIGIT = mapOf(
        "0" to '0', "zero" to '0', "oh" to '0', "shunya" to '0', "शून्य" to '0', "शून्या" to '0', "जीरो" to '0', "ज़िरो" to '0', "ज़ीरो" to '0', "जिरो" to '0', "०" to '0',
        "1" to '1', "one" to '1', "ek" to '1', "एक" to '1', "वन" to '1', "वैन" to '1', "१" to '1',
        "2" to '2', "two" to '2', "do" to '2', "दो" to '2', "दू" to '2', "टू" to '2', "तू" to '2', "२" to '2',
        "3" to '3', "three" to '3', "teen" to '3', "तीन" to '3', "थ्री" to '3', "ट्री" to '3', "३" to '3',
        "4" to '4', "four" to '4', "char" to '4', "chaar" to '4', "चार" to '4', "फोर" to '4', "फ़ोर" to '4', "४" to '4',
        "5" to '5', "five" to '5', "paanch" to '5', "panch" to '5', "पांच" to '5', "पाँच" to '5', "पाच" to '5', "फाइव" to '5', "फ़ाइव" to '5', "५" to '5',
        "6" to '6', "six" to '6', "chhe" to '6', "cheh" to '6', "छह" to '6', "छः" to '6', "छे" to '6', "छै" to '6', "छ" to '6', "सिक्स" to '6', "६" to '6',
        "7" to '7', "seven" to '7', "saat" to '7', "sat" to '7', "सात" to '7', "सेवन" to '7', "सैवन" to '7', "७" to '7',
        "8" to '8', "eight" to '8', "aath" to '8', "ath" to '8', "आठ" to '8', "आट" to '8', "एट" to '8', "ऐट" to '8', "८" to '8',
        "9" to '9', "nine" to '9', "nau" to '9', "नौ" to '9', "नो" to '9', "नव" to '9', "नाइन" to '9', "नाईन" to '9', "९" to '9',
        "*" to '*', "star" to '*', "asterisk" to '*', "स्टार" to '*', "स्टार्ट" to '*', "तारा" to '*',
        "#" to '#', "hash" to '#', "pound" to '#', "हैश" to '#', "हॅश" to '#', "हश" to '#', "हेश" to '#', "हैस" to '#',
    )

    private const val DIGIT_TOKEN =
        "(?:[0-9*#०-९]|zero|one|two|three|four|five|six|seven|eight|nine|star|asterisk|hash|pound|" +
            "ek|do|teen|char|chaar|paanch|panch|chhe|cheh|saat|aath|nau|shunya|" +
            "एक|दो|दू|तीन|चार|पांच|पाँच|पाच|छह|छः|छे|छै|छ|सात|आठ|आट|नौ|नो|नव|शून्य|शून्या|जीरो|ज़िरो|ज़ीरो|जिरो|स्टार|स्टार्ट|तारा|हैश|हॅश|हश|हेश|हैस|" +
            "वन|वैन|टू|तू|थ्री|ट्री|फोर|फ़ोर|फाइव|फ़ाइव|सिक्स|सेवन|सैवन|एट|ऐट|नाइन|नाईन)"

    private const val HI_PRESS_VERB =
        "(?:दबा(?:एं|एँ|इए|इये|ईये|यें|ये|ए|ना|ने|ई)?|दाब(?:ें|े)|टपा(?:एँ|एं|ए)?|तबा(?:एँ|एं|ए)?|प्रेस\\s*कर(?:ें|े|ो|ना)?|प्रेस\\s*कीजिए|डायल\\s*कर(?:ें|े|ो)?|चुन(?:ें|े))"

    // Sequential triggers work even when SpeechRecognizer outputs zero punctuation between options:
    // 1) Hindi full & flexible: "<label> [के लिए/हेतु/पर/को/तो] [कृपया] <digit> दबाएं/दबाइए/प्रेस करें"
    private val HI_TRIGGER = Regex(
        """(?:(?:के\s+(?:लिए|लिये)|हेतु|पर|को|तो)\s+)?(?:कृपया\s+|सीधे\s+)?($DIGIT_TOKEN)\s*$HI_PRESS_VERB""",
    )

    // 1a) Hindi shorthand list: "<label> के लिए <digit>" (e.g. "बैलेंस के लिए 1, डेटा के लिए 2, रिचार्ज के लिए 3 दबाएं")
    // Negative lookahead skips units like "28 दिन के लिए 299 रुपये"
    private val HI_SHORTHAND = Regex(
        """(?:के\s+(?:लिए|लिये)|हेतु)\s+(?:कृपया\s+)?($DIGIT_TOKEN)(?=\s*(?:[,।.;!?]|$|\s+(?!दिन|रुपये|रुपए|जीबी|एमबी|मिनट|घंटे|सेकंड|महीने|साल|हफ्ते|लाख|हजार|प्रतिशत|days|rupees|gb|mb|min|hr)))""",
        RegexOption.IGNORE_CASE,
    )

    // 1b) Hindi forward: "दबाएं/दबाइए <digit> <label> के लिए"
    private val HI_FORWARD = Regex(
        """(?:कृपया\s+)?$HI_PRESS_VERB\s+($DIGIT_TOKEN)\s+([^.,।;!?]{2,90}?)\s+(?:के\s+(?:लिए|लिये)|हेतु)(?=\s|$|[.,।;!?])""",
    )

    // 1c) Devanagari-transliterated English reverse: "फॉर <label> प्रेस/डायल/क्रिस <digit>"
    // Real Pixel 9 STT consistently hears Indian-accented "press" as "क्रिस" / "chris" / "chrish"
    private val DEV_EN_FOR_PRESS = Regex(
        """(?:फॉर|फ़ॉर|टू)?\s*(इंग्लिश|हिंदी|हिन्दी|[^.,।;!?]{2,60}?)\s+(?:प्लीज़\s+|प्लीज\s+)?(?:प्रेस|डायल|एंटर|क्रिस)\s+($DIGIT_TOKEN)""",
    )

    // 1d) Devanagari-transliterated English forward: "प्रेस/डायल <digit> फॉर/टू <label>"
    private val DEV_EN_PRESS_FOR = Regex(
        """(?:प्लीज़\s+|प्लीज\s+)?(?:प्रेस|डायल|एंटर)\s+($DIGIT_TOKEN)\s*(?:,\s*)?(?:फॉर|फ़ॉर|टू)\s+([^.,।;!?]{2,90}?)(?=\s*(?:[.,।;!?]|(?:प्रेस|डायल|फॉर|फ़ॉर)\s|$))""",
    )

    // 2) Hinglish: "<anything> ke liye [kripya] <digit> dabayein/dabaen/press karein"
    private val HINGLISH_TRIGGER = Regex(
        """\bke\s+liye\s*(?:kripya\s+)?($DIGIT_TOKEN)\s*(?:daba(?:yein|yen|ye|en|ein|iye|o|na)?|press\s+kar(?:ein|o|en)?)""",
        RegexOption.IGNORE_CASE,
    )

    // 3) English reverse: "For/To <label>, [please] press/dial/enter/chris <digit>"
    private val EN_FOR_PRESS = Regex(
        """\b(?:for|to|if\s+you\s+(?:want|would\s+like)\s+to)\s+([^.,।;!?]{2,90}?)\s*(?:,\s*)?(?:please\s+)?(?:press|dial|enter|hit|select|chris|chrish)\s+(?:key\s+|number\s+)?($DIGIT_TOKEN)\b""",
        RegexOption.IGNORE_CASE,
    )

    // 4) English forward: "[please] press/dial <digit>[,] for/to <label>"
    private val EN_PRESS_FOR = Regex(
        """(?:please\s+)?(?:press|dial|enter|hit|select)\s+(?:key\s+|number\s+)?($DIGIT_TOKEN)\s*(?:,\s*)?(?:for|to)\s+([^.,।;!?]{2,120}?)(?=\s*(?:[.,।;!?]|(?:please\s+)?(?:press|dial|enter)\s|\bfor\s|\band\s+(?:press|for)\s|\b(?:[0-9*#]|one|two|three|four|five|six|seven|eight|nine|zero|star|hash)\s+(?:for|to)\s|$))""",
        RegexOption.IGNORE_CASE,
    )

    // 4b) English shorthand continuation after an IVR trigger: ", 2 for Hindi, 3 for Tamil" or ", for Hindi 2"
    private val EN_SHORTHAND_FORWARD = Regex(
        """(?:,\s*|\band\s+|\bor\s+|\s+)($DIGIT_TOKEN)\s+(?:for|to)\s+([^.,।;!?]{2,80}?)(?=\s*(?:[.,।;!?]|(?:please\s+)?(?:press|dial|enter)\s|\b(?:[0-9*#]|one|two|three|four|five|six|seven|eight|nine|zero|star|hash)\s+(?:for|to)\s|$))""",
        RegexOption.IGNORE_CASE,
    )

    private val EN_SHORTHAND_REVERSE = Regex(
        """\bfor\s+([^.,।;!?]{2,60}?)\s+($DIGIT_TOKEN)(?=\s*(?:[,.;!?]|$|\s+(?:for|and|or|press|dial)\b))""",
        RegexOption.IGNORE_CASE,
    )

    private val HAS_IVR_CUE = Regex(
        """(?:press|dial|enter|दबा|दाब|प्रेस|डायल|daba|के\s+(?:लिए|लिये)\s+$DIGIT_TOKEN)""",
        RegexOption.IGNORE_CASE,
    )

    private val PREV_TRIGGER_CUT = Regex(
        """^.*(?:$HI_PRESS_VERB|\b(?:press|dial|enter|chris|chrish)\s+$DIGIT_TOKEN\b|(?:प्रेस|डायल|क्रिस)\s+$DIGIT_TOKEN|\bdaba(?:yein|yen|ye|en|ein|iye|o|na)?\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val LEADING_NOISE = Regex(
        """^(?:and\s+|or\s+|please\s+|your\s+|the\s+|our\s+|any\s+|more\s+information\s+(?:on|about)\s+|know\s+(?:your\s+)?|check\s+(?:your\s+)?|hear\s+|speak\s+(?:with|to)\s+(?:our\s+|a\s+|an\s+)?|talk\s+to\s+(?:our\s+|a\s+|an\s+)?|go\s+back\s+to\s+(?:the\s+)?|return\s+to\s+(?:the\s+)?|continue\s+in\s+|select\s+|कृपया\s+|अपने\s+|अपनी\s+|अपना\s+|आपके\s+|आपकी\s+|आपका\s+|हमारे\s+|और\s+|या\s+फिर\s+|या\s+|के\s+लिए\s+|के\s+लिये\s+|नहीं\s+|$HI_PRESS_VERB\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_NOISE = Regex(
        """\s*(?:please|now|key|button|option|कृपया|अभी|की|बटन|करने|करना|जानने|पाने|जाने|के\s+लिए|के\s+लिये|हेतु|की\s+जानकारी|का\s+अनुरोध|से\s+जुड़ी|चाहते\s+हैं|हैं|है)$""",
        RegexOption.IGNORE_CASE,
    )

    private val SENTENCE_SPLIT = Regex("""[.,।;!?]""")

    /** parses all DTMF options found in [transcript], preserving order of appearance */
    fun parse(transcript: String): List<Option> {
        if (transcript.isBlank()) return emptyList()
        val found = LinkedHashMap<Char, Pair<Int, String>>() // digit -> (position, cleanLabel)

        fun record(pos: Int, rawDigit: String, rawLabel: String, fromEnd: Boolean = false) {
            val digit = toDigit(rawDigit) ?: return
            val label = tidyLabel(rawLabel, fromEnd = fromEnd)
            if (label.length < 2) return
            val prev = found[digit]
            if (prev == null || (label.length > prev.second.length && prev.second.length < 10)) {
                found[digit] = (prev?.first ?: pos) to label
            }
        }

        val claimed = ArrayList<IntRange>()
        fun overlapsClaimed(r: IntRange) = claimed.any { it.first <= r.last && r.first <= it.last }

        // 1) Forward Hindi ("दबाएं 1 बैलेंस के लिए") before reverse so cursors don't collide
        for (m in HI_FORWARD.findAll(transcript)) {
            claimed += m.range
            record(m.range.first, m.groupValues[1], m.groupValues[2], fromEnd = false)
        }

        // 2) Sequential scan for Hindi triggers ("<label> के लिए/तो <digit> दबाएं") AND shorthand ("<label> के लिए <digit>")
        // Collect both explicit triggers and shorthand items, ordered by position, so cursor advances past each item
        val hiEvents = buildList {
            for (m in HI_TRIGGER.findAll(transcript)) {
                if (!overlapsClaimed(m.range)) add(Triple(m.range, m.groupValues[1], true))
            }
            if (HAS_IVR_CUE.containsMatchIn(transcript)) {
                for (m in HI_SHORTHAND.findAll(transcript)) {
                    val r = m.range
                    if (!overlapsClaimed(r) && none { it.first.first <= r.last && r.first <= it.first.last }) {
                        add(Triple(r, m.groupValues[1], false))
                    }
                }
            }
        }.sortedBy { it.first.first }

        var hiCursor = 0
        for ((range, rawDigit, _) in hiEvents) {
            if (range.first < hiCursor) continue
            val before = transcript.substring(hiCursor, range.first)
            val clause = tailClause(before)
            record(range.first, rawDigit, clause, fromEnd = true)
            claimed += range
            hiCursor = range.last + 1
        }

        // 3) Sequential scan for Hinglish triggers
        var hgCursor = 0
        for (m in HINGLISH_TRIGGER.findAll(transcript)) {
            val before = transcript.substring(hgCursor, m.range.first)
            val clause = tailClause(before)
            record(m.range.first, m.groupValues[1], clause, fromEnd = true)
            hgCursor = m.range.last + 1
        }

        // 4) Forward ("press <digit> for <label>") runs BEFORE reverse ("for <label> press <digit>")
        // so unpunctuated chains like "press 2 for recharge press 9 for agent" never steal "for recharge press 9"
        for (m in DEV_EN_PRESS_FOR.findAll(transcript)) {
            claimed += m.range
            record(m.range.first, m.groupValues[1], m.groupValues[2], fromEnd = false)
        }
        for (m in DEV_EN_FOR_PRESS.findAll(transcript)) {
            if (!overlapsClaimed(m.range)) {
                claimed += m.range
                record(m.range.first, m.groupValues[2], m.groupValues[1], fromEnd = true)
            }
        }

        var hadExplicitEnglish = false
        for (m in EN_PRESS_FOR.findAll(transcript)) {
            claimed += m.range
            hadExplicitEnglish = true
            record(m.range.first, m.groupValues[1], m.groupValues[2], fromEnd = false)
        }
        for (m in EN_FOR_PRESS.findAll(transcript)) {
            if (!overlapsClaimed(m.range)) {
                claimed += m.range
                hadExplicitEnglish = true
                record(m.range.first, m.groupValues[2], m.groupValues[1], fromEnd = true)
            }
        }

        // 5) English shorthand continuations (", 2 for Hindi, 3 for Tamil" or ", for Hindi 2") once an IVR press cue is present
        if (hadExplicitEnglish) {
            for (m in EN_SHORTHAND_FORWARD.findAll(transcript)) {
                if (!overlapsClaimed(m.range)) {
                    claimed += m.range
                    record(m.range.first, m.groupValues[1], m.groupValues[2], fromEnd = false)
                }
            }
            for (m in EN_SHORTHAND_REVERSE.findAll(transcript)) {
                if (!overlapsClaimed(m.range)) {
                    claimed += m.range
                    record(m.range.first, m.groupValues[2], m.groupValues[1], fromEnd = true)
                }
            }
        }

        return found.entries.sortedBy { it.value.first }.map { Option(it.key, it.value.second) }
    }

    /** takes the relevant clause after the last sentence break or earlier Hindi/English press-digit phrase */
    private fun tailClause(before: String): String {
        val afterPunc = before.split(SENTENCE_SPLIT).lastOrNull().orEmpty()
        val afterPrev = afterPunc.replace(PREV_TRIGGER_CUT, "")
        return afterPrev.trim().takeLast(220)
    }

    /** merges freshly parsed options with optional Nano-polished options or cached options */
    fun merge(base: List<Option>, polished: List<Option>): List<Option> {
        val byDigit = LinkedHashMap<Char, Option>()
        base.forEach { byDigit[it.digit] = it }
        polished.forEach { opt ->
            val clean = tidyLabel(opt.label)
            if (clean.length >= 2) byDigit[opt.digit] = Option(opt.digit, clean, cached = opt.cached)
        }
        return byDigit.values.toList()
    }

    internal fun toDigit(raw: String): Char? = WORD_TO_DIGIT[raw.trim().lowercase()]

    internal fun tidyLabel(raw: String, fromEnd: Boolean = false): String {
        var s = raw.trim().replace(Regex("\\s+"), " ")
        val lastClause = s.substringAfterLast(" press ").let { if (it.length < s.length) it.substringAfter(" ", it) else s }
        s = lastClause.trim()
        // For reverse triggers ("... <label> के लिए 2 दबाएं"), only inspect the tail right before the trigger
        // so an earlier unpunctuated greeting never hijacks the option label
        if (fromEnd && s.length > 72) {
            s = s.takeLast(72).substringAfter(' ', s.takeLast(72)).trim()
        }
        val lower = s.lowercase()
        when {
            "customer care" in lower || "representative" in lower || "advisor" in lower || "executive" in lower || "agent" in lower || "operator" in lower || "कस्टमर केयर" in s || "प्रतिनिधि" in s || "अधिकारी" in s ->
                return "Talk to agent"
            "repeat" in lower || "again" in lower || "दोबारा" in s || "दोहराने" in s || "दोहरानी" in s || "dobara" in lower ->
                return "Repeat menu"
            "previous menu" in lower || "पिछले मेन्यू" in s || "पिछले मेनू" in s ->
                return "Previous menu"
            "main menu" in lower || "मेन मेन्यू" in s || "मेन मेनू" in s || "मुख्य मेन्यू" in s || "मुख्य मेनू" in s ->
                return "Main menu"
            Regex("""\benglish\b|इंग्लिश|अंग्रेजी|अंग्रेज़ी""", RegexOption.IGNORE_CASE).containsMatchIn(s) && s.length <= 40 ->
                return "English"
            Regex("""\bhindi\b|हिंदी|हिन्दी""", RegexOption.IGNORE_CASE).containsMatchIn(s) && s.length <= 45 ->
                return "Hindi"
        }
        // Long rambling Indian IVR clauses ("A या फिर B या C करने"): pick the relevant subject side
        if (s.length > 48) {
            val parts = s.split(Regex("""\s+(?:या फिर|यानी|या|or)\s+""", RegexOption.IGNORE_CASE))
            val picked = (if (fromEnd) parts.lastOrNull() else parts.firstOrNull()).orEmpty().trim()
            if (picked.length >= 4) s = picked
        }
        repeat(3) {
            s = s.replace(LEADING_NOISE, "").replace(TRAILING_NOISE, "").trim()
        }
        val tokens = s.split(' ').filter { it.isNotEmpty() }
        val words = if (fromEnd) tokens.takeLast(5) else tokens.take(5)
        val joined = words.joinToString(" ").trim(',', ';', ':', '-')
        return joined.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}

/**
 * Remembers discovered IVR menus per business number and DTMF path (e.g. "1800123456" at path "" or "2"),
 * so repeat calls show likely options immediately before the 45-second disclaimer finishes.
 */
class IvrCache(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "ivr_menus.json"))

    @Synchronized
    fun lookup(number: String, path: String): List<IvrParser.Option> {
        val key = keyOf(number) ?: return emptyList()
        val root = readJson()
        val paths = root.optJSONObject(key)?.optJSONObject("paths") ?: return emptyList()
        val arr = paths.optJSONArray(path) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val d = obj.optString("d").firstOrNull() ?: continue
                val l = obj.optString("l").takeIf { it.isNotBlank() } ?: continue
                add(IvrParser.Option(d, l, cached = true))
            }
        }
    }

    @Synchronized
    fun save(number: String, path: String, options: List<IvrParser.Option>) {
        val key = keyOf(number) ?: return
        val live = options.filter { !it.cached }
        if (live.isEmpty()) return
        val root = readJson()
        val entry = root.optJSONObject(key) ?: JSONObject()
        val paths = entry.optJSONObject("paths") ?: JSONObject()
        val arr = JSONArray()
        live.forEach { opt -> arr.put(JSONObject().put("d", opt.digit.toString()).put("l", opt.label)) }
        paths.put(path, arr)
        entry.put("at", System.currentTimeMillis()).put("paths", paths)
        root.put(key, entry)
        prune(root)
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString())
            tmp.renameTo(file)
        }
    }

    @Synchronized
    fun count(): Int = readJson().length()

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
    }

    private fun keyOf(number: String): String? = number.filter { it.isDigit() }.takeLast(10).takeIf { it.length >= 4 }

    private fun readJson(): JSONObject =
        if (!file.exists()) JSONObject() else runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    private fun prune(root: JSONObject) {
        if (root.length() <= MAX_NUMBERS) return
        val oldest = root.keys().asSequence()
            .map { it to (root.optJSONObject(it)?.optLong("at") ?: 0L) }
            .sortedBy { it.second }
            .take(root.length() - MAX_NUMBERS)
            .map { it.first }
            .toList()
        oldest.forEach(root::remove)
    }

    private companion object {
        const val MAX_NUMBERS = 100
    }
}
