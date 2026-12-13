import groovy.json.JsonSlurper
import java.io.File
import uniffi.voicepad_core.*

/** The fixtures, through the generated Kotlin binding. Every case names its rule. */
fun main(args: Array<String>) {
    var total = 0
    for (path in args) {
        @Suppress("UNCHECKED_CAST")
        val cases = JsonSlurper().parse(File(path)) as List<Map<String, Any>>
        for (c in cases) verify(c)
        total += cases.size
        println("kotlin: ${cases.size} cases agree (${path.substringAfterLast('/')})")
    }
    println("kotlin: $total cases agree")
}

/** KeptTooShort -> KEPT_TOO_SHORT: the name a Kotlin enum entry has for a fixture variant. */
private fun shout(name: String) = name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").uppercase()

private fun Map<String, Any>.text(key: String) = this[key] as? String ?: ""
private fun Map<String, Any>.number(key: String) = (this[key] as Number).toDouble()
private fun Map<String, Any>.whole(key: String) = (this[key] as Number).toLong()
private fun Map<String, Any>.flag(key: String) = this[key] as Boolean
private fun Map<String, Any>.count(key: String) = whole(key).toUInt()
private fun Map<String, Any>.maybeWhole(key: String) = (this[key] as? Number)?.toLong()
private fun Map<String, Any>.list(key: String): List<Any> {
    @Suppress("UNCHECKED_CAST")
    return this[key] as? List<Any> ?: emptyList<Any>()
}

private fun expectText(c: Map<String, Any>, got: String) =
    check(got == c["expected"] as String) { "${c["name"]}: $got != ${c["expected"]}" }

private fun expectTexts(c: Map<String, Any>, got: List<String>) {
    val expected = (c["expected"] as List<*>).map { it as String }
    check(got == expected) { "${c["name"]}: $got != $expected" }
}

private fun expectFlag(c: Map<String, Any>, got: Boolean) =
    check(got == c["expected"] as Boolean) { "${c["name"]}: $got != ${c["expected"]}" }

private fun expectWhole(c: Map<String, Any>, got: Long) =
    check(got == (c["expected"] as Number).toLong()) { "${c["name"]}: $got != ${c["expected"]}" }

private fun expectOptionalWhole(c: Map<String, Any>, got: Long?) =
    check(got == (c["expected"] as? Number)?.toLong()) { "${c["name"]}: $got != ${c["expected"]}" }

private fun expectSeconds(c: Map<String, Any>, got: Double?) {
    val expected = c["expected"] as? Number
    val ok = if (got == null || expected == null) got == null && expected == null
    else kotlin.math.abs(got - expected.toDouble()) < 1e-9
    check(ok) { "${c["name"]}: $got != $expected" }
}

/** An outcome or action: the fixture holds the Rust variant name. */
private fun expectName(c: Map<String, Any>, got: String?) {
    val expected = (c["expected"] as? String)?.let(::shout)
    check(got == expected) { "${c["name"]}: $got != $expected" }
}

private fun splitRule(c: Map<String, Any>): SplitRule = when (c.text("split_rule")) {
    "Off" -> SplitRule.Off
    "Silence" -> SplitRule.Silence(seconds = c.number("seconds"))
    "Every" -> SplitRule.Every(minutes = c.number("minutes"))
    "EveryOrSilence" -> SplitRule.EveryOrSilence(
        minutes = c.number("minutes"),
        seconds = c.number("seconds"),
    )
    else -> error("${c["name"]}: unknown split rule")
}

private fun view(c: Map<String, Any>): SplitView {
    @Suppress("UNCHECKED_CAST")
    val v = c["view"] as Map<String, Any>
    return SplitView(
        noteStart = v.whole("note_start"),
        detectedUpTo = v.whole("detected_up_to"),
        recordedUpTo = v.whole("recorded_up_to"),
        lastVoiceEnd = v.whole("last_voice_end"),
        hasVoice = v.flag("has_voice"),
        speaking = v.flag("speaking"),
        rate = v.whole("rate").toInt(),
    )
}

private fun passView(c: Map<String, Any>): PassView? {
    if (!c.flag("has_pass")) return null
    return PassView(
        heardUpTo = c.whole("heard_up_to"),
        running = c.flag("pass_running"),
        finished = c.flag("pass_finished"),
        stoppable = c.flag("pass_stoppable"),
        tookMs = c.count("took_ms"),
    )
}

private fun finalLimits(c: Map<String, Any>): FinalLimits {
    @Suppress("UNCHECKED_CAST")
    val l = c["limits"] as? Map<String, Any>
        ?: return FinalLimits(
            minSeconds = 2.0,
            maxSeconds = 20.0,
            timeoutMs = 10_000u,
            minLanguageWords = 4u,
        )
    return FinalLimits(
        minSeconds = l.number("min_seconds"),
        maxSeconds = l.number("max_seconds"),
        timeoutMs = l.count("timeout_ms"),
        minLanguageWords = l.count("min_language_words"),
    )
}

private fun passLimits(c: Map<String, Any>): PassLimits {
    @Suppress("UNCHECKED_CAST")
    val l = c["limits"] as Map<String, Any>
    return PassLimits(
        maxSeconds = l.number("max_seconds"),
        waitBudgetMs = l.count("wait_budget_ms"),
        audioSecondsPerWallSecond = l.number("audio_seconds_per_wall_second"),
    )
}

private fun entries(c: Map<String, Any>): List<WordEntry> = c.list("entries").map {
    @Suppress("UNCHECKED_CAST")
    val e = it as Map<String, Any>
    WordEntry(spoken = e.text("spoken"), written = e.text("written"))
}

private fun verify(c: Map<String, Any>) {
    when (c.text("rule")) {
        "clean_transcript" -> expectText(c, cleanTranscript(c.text("text"), c.number("seconds")))
        "is_substantive" -> expectFlag(c, isSubstantive(c.text("text")))
        "is_only_fillers" -> expectFlag(c, isOnlyFillers(c.text("text")))
        "is_speech_segment" -> expectFlag(c, isSpeechSegment(c.text("text")))
        "fillers" -> expectTexts(c, fillers())
        "correct_words" -> {
            val once = correctWords(c.text("text"), entries(c))
            val twice = correctWords(once, entries(c))
            check(twice == once) { "${c["name"]}: not idempotent ($once -> $twice)" }
            expectText(c, once)
        }
        "new_words" -> expectTexts(
            c,
            newWords(
                before = c.text("before"),
                after = c.text("after"),
                known = c.list("known").map { it as String },
            ),
        )
        "final_skip" -> expectName(
            c,
            finalSkip(c.number("seconds"), c.count("live_words"), finalLimits(c))?.name,
        )
        "final_problem" -> expectName(
            c,
            finalProblem(c.count("live_words"), c.count("final_words"))?.name,
        )
        "final_lost_language" -> expectName(
            c,
            finalLostLanguage(c.text("live"), c.text("final"), c.count("min_language_words"))?.name,
        )
        "final_verdict" -> expectName(
            c,
            finalVerdict(
                live = c.text("live"),
                finalText = c.text("final"),
                liveWords = c.count("live_words"),
                finalWords = c.count("final_words"),
                limits = finalLimits(c),
            ).name,
        )
        "word_count" -> expectWhole(c, wordCount(c.text("text")).toLong())
        "cjk_word_count" -> expectWhole(c, cjkWordCount(c.text("text")).toLong())
        "should_split" -> expectFlag(
            c,
            shouldSplit(
                view = view(c),
                rule = splitRule(c),
                pauseSeconds = c.number("pause_seconds"),
                graceSeconds = c.number("grace_seconds"),
                customSeconds = c.number("custom_seconds"),
            ),
        )
        "seconds_until_split" -> expectSeconds(
            c,
            secondsUntilSplit(
                view = view(c),
                rule = splitRule(c),
                pauseSeconds = c.number("pause_seconds"),
                graceSeconds = c.number("grace_seconds"),
                customSeconds = c.number("custom_seconds"),
            ),
        )
        "behind_seconds" -> expectWhole(
            c,
            behindSeconds(
                recordedUpTo = c.whole("recorded_up_to"),
                oldestWaitingEnd = c.maybeWhole("oldest_waiting_end"),
                rate = c.whole("rate").toInt(),
                noticeSeconds = c.whole("notice_seconds"),
            ),
        )
        "oldest_waiting" -> expectOptionalWhole(
            c,
            oldestWaiting(
                inFlightEnd = c.maybeWhole("in_flight_end"),
                pendingEnds = c.list("pending_ends").map { (it as Number).toLong() },
            ),
        )
        "settled_up_to" -> expectWhole(
            c,
            settledUpTo(
                committedUpTo = c.whole("committed_up_to"),
                detectedUpTo = c.whole("detected_up_to"),
                idle = c.flag("idle"),
                rate = c.whole("rate").toInt(),
            ),
        )
        "room_level_db" -> expectSeconds(
            c,
            roomLevelDb(c.list("block_levels_db").map { (it as Number).toDouble() }),
        )
        "counts_as_talking" -> expectFlag(
            c,
            countsAsTalking(
                hasVoice = c.flag("has_voice"),
                seconds = c.number("seconds"),
                levelDb = c.number("level_db"),
                roomDb = (c["room_db"] as? Number)?.toDouble(),
            ),
        )
        "plan_pass" -> expectName(
            c,
            planPass(
                view = view(c),
                pass = passView(c),
                limits = passLimits(c),
                modelBusy = c.flag("model_busy"),
                rule = splitRule(c),
            ).name,
        )
        else -> error("${c["name"]}: unknown rule")
    }
}
