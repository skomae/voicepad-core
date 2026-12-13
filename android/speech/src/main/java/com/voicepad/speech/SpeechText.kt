package com.voicepad.speech

/**
 * Text preparation for a local English voice. Pure Kotlin so it can be unit-tested.
 *
 * A local neural voice looks every word up in a pronunciation dictionary and silently
 * skips the words it doesn't find, digits included ("3:45" came out as nothing in
 * testing). So numbers are spelled out first, and a sentence that still has unknown
 * words is left to the phone's own voice, which can say anything.
 *
 * One implementation for every app: the copy in VoicePad and Universal is this one
 * without [chunks], and the copies had already started to drift.
 */
object SpeechText {
    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SCALES = listOf(1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand")

    /** 0 … 999 999 999 999 in words: 1984 → "one thousand nine hundred eighty four". */
    fun numberToWords(n: Long): String {
        if (n < 0) return "minus " + numberToWords(-n)
        if (n < 20) return ONES[n.toInt()]
        if (n < 100) return TENS[(n / 10).toInt()] + if (n % 10 != 0L) " " + ONES[(n % 10).toInt()] else ""
        if (n < 1000) return ONES[(n / 100).toInt()] + " hundred" + if (n % 100 != 0L) " " + numberToWords(n % 100) else ""
        for ((scale, name) in SCALES) {
            if (n >= scale) {
                val rest = n % scale
                return numberToWords(n / scale) + " " + name + if (rest != 0L) " " + numberToWords(rest) else ""
            }
        }
        return n.toString()
    }

    /** Reads a run of digits one by one (for long numbers such as phone numbers). */
    private fun digits(s: String) = s.map { ONES[it - '0'] }.joinToString(" ")

    private fun integer(s: String): String {
        val plain = s.replace(",", "")
        return if (plain.length > 12) digits(plain) else numberToWords(plain.toLong())
    }

    private val TIME = Regex("""\b(\d{1,2}):(\d{2})\b""")
    private val MONEY = Regex("""\$(\d[\d,]*)(?:\.(\d{2}))?""")
    private val PERCENT = Regex("""(\d[\d,]*(?:\.\d+)?)\s?%""")
    private val DECIMAL = Regex("""\b(\d[\d,]*)\.(\d+)\b""")
    private val ORDINAL = Regex("""\b(\d+)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
    private val INTEGER = Regex("""\b\d{1,3}(?:,\d{3})+\b|\b\d+\b""")
    private val GLUED = Regex("""(\d)([A-Za-z])|([A-Za-z])(\d)""")

    /** English text with its numbers, times, prices and percentages written out in words. */
    fun spellNumbers(text: String): String {
        var s = text
        // "45pm" → "45 pm", "mp3" → "mp 3", so each part can be read.
        s = GLUED.replace(s) { m -> if (m.groupValues[1].isNotEmpty()) "${m.groupValues[1]} ${m.groupValues[2]}" else "${m.groupValues[3]} ${m.groupValues[4]}" }
        s = s.replace(Regex("""(\d+) (st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "$1$2")
        s = TIME.replace(s) { m ->
            val (h, min) = m.destructured
            val minutes = min.toInt()
            numberToWords(h.toLong()) + when {
                minutes == 0 -> " o'clock"
                minutes < 10 -> " oh " + numberToWords(minutes.toLong())
                else -> " " + numberToWords(minutes.toLong())
            }
        }
        s = MONEY.replace(s) { m ->
            val dollars = integer(m.groupValues[1])
            val cents = m.groupValues[2].takeIf { it.isNotEmpty() && it != "00" }?.let { " and " + numberToWords(it.toLong()) + " cents" } ?: ""
            "$dollars dollars$cents"
        }
        s = PERCENT.replace(s) { m -> spellNumbers(m.groupValues[1]) + " percent" }
        s = DECIMAL.replace(s) { m -> integer(m.groupValues[1]) + " point " + digits(m.groupValues[2]) }
        s = ORDINAL.replace(s) { m -> ordinal(m.groupValues[1].toLong()) }
        s = INTEGER.replace(s) { m -> integer(m.value) }
        return s
    }

    private fun ordinal(n: Long): String {
        val words = numberToWords(n)
        val last = words.substringAfterLast(' ')
        val irregular = mapOf(
            "one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
            "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth",
        )
        val fixed = irregular[last] ?: when {
            last.endsWith("y") -> last.dropLast(1) + "ieth"
            else -> last + "th"
        }
        return words.dropLast(last.length) + fixed
    }

    private val WORD = Regex("""[A-Za-z]+(?:'[A-Za-z]+)*""")

    /** The words of [text] the way the dictionary lists them: lower case, apostrophes kept. */
    fun words(text: String): List<String> = WORD.findAll(text).map { it.value.lowercase() }.toList()

    /**
     * Words of [text] missing from [known] (each would be skipped, not spoken), in the
     * order they first appear and each counted once.
     */
    fun unknownWords(text: String, known: Set<String>): Set<String> {
        val out = LinkedHashSet<String>()
        for (word in words(text)) if (word !in known) out += word
        return out
    }

    /**
     * The words in a pronunciation dictionary with lines like
     * `adjusted || ɐ d ʒˈ ʌ s t ᵻ d`. Multi-word entries add each word.
     */
    fun dictionaryWords(lines: Sequence<String>): Set<String> {
        val out = HashSet<String>(200_000)
        for (line in lines) {
            if (line.startsWith("#")) continue
            val entry = line.substringBefore("||", "").trim()
            if (entry.isEmpty()) continue
            for (w in entry.split(' ')) if (w.isNotEmpty()) out += w.lowercase()
        }
        return out
    }

    private val STAGE_DIRECTION = Regex("""\*+[^*]+\*+""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val WHITESPACE = Regex("""\s+""")

    /** Curly punctuation that is not in a phoneme inventory, mapped to ASCII. */
    private val PUNCTUATION = mapOf(
        '\u2018' to '\'', '\u2019' to '\'', '\u201A' to '\'', '\u201B' to '\'',
        '\u201C' to '"', '\u201D' to '"', '\u201E' to '"', '\u201F' to '"',
        '\u2013' to ',', '\u2014' to ',', '\u2212' to '-',
        '\u2026' to '.', '\u00A0' to ' ',
    )

    /**
     * Text a local English voice can actually say.
     *
     * A neural phonemiser can have no fallback for a segment it cannot reduce to at
     * least one phoneme: the empty token sequence reaches an ONNX `Expand` node and
     * **aborts the process** (SIGABRT, no Java exception to catch). Roleplay text is
     * full of exactly that shape — `*She smiles.*` asterisk runs, em dashes, curly
     * quotes — so the text is cleaned before it is ever handed to the native call.
     *
     * Rules:
     *  - `*stage directions*` are removed, not spoken. They are directions to the
     *    player, and their asterisks are the crash risk.
     *  - curly punctuation becomes the ASCII it was standing in for.
     *  - anything that is not a letter, digit, space or the handful of punctuation
     *    marks speech uses is turned into a space. Emoji, box drawing and symbols
     *    never reach the voice.
     *  - whitespace collapses, and a result with no letters or digits is empty so the
     *    caller can skip saying nothing.
     */
    fun forSpeech(text: String): String {
        var s = STAGE_DIRECTION.replace(text, " ")
        s = buildString(s.length) {
            for (ch in java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)) {
                val mapped = PUNCTUATION[ch] ?: ch
                append(if (mapped.isLetterOrDigit() || mapped in ALLOWED_PUNCTUATION || mapped.isWhitespace()) mapped else ' ')
            }
        }
        s = WHITESPACE.replace(s, " ").trim()
        return if (s.none { it.isLetterOrDigit() }) "" else s
    }

    private val ALLOWED_PUNCTUATION = setOf('.', ',', '!', '?', ';', ':', '\'', '"', '-', '(', ')')

    /**
     * Splits [text] into speakable pieces at sentence boundaries, packing up to
     * [maxChars] per piece.
     *
     * The cap exists because a native voice is happiest with a sentence, and because a
     * long reply then starts playing after the first sentence instead of after the
     * whole paragraph has been synthesised. A piece longer than the cap (a run-on with
     * no punctuation) is hard-split rather than dropped.
     *
     * A cap below 1 is treated as 1, so a caller that computed it cannot make this
     * loop for ever.
     */
    fun chunks(text: String, maxChars: Int = 240): List<String> {
        if (text.isBlank()) return emptyList()
        val cap = maxChars.coerceAtLeast(1)
        val sentences = Regex("""(?<=[.!?])\s+|\n+""").split(text).map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                out += current.toString()
                current.clear()
            }
        }
        for (sentence in sentences) {
            var rest = sentence
            while (rest.length > cap) {
                flush()
                out += rest.take(cap).trim()
                rest = rest.drop(cap).trim()
            }
            if (current.isEmpty()) {
                current.append(rest)
            } else if (current.length + 1 + rest.length <= cap) {
                current.append(' ').append(rest)
            } else {
                flush()
                current.append(rest)
            }
        }
        flush()
        return out
    }
}
