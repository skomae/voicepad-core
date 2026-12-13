// The fixtures, through the generated Swift binding.
//
// Every case names its rule, so one run covers every rule and `run.sh` loops over
// `fixtures/*.json`.
import Foundation

func cases(_ path: String) -> [[String: Any]] {
    let data = try! Data(contentsOf: URL(fileURLWithPath: path))
    return try! JSONSerialization.jsonObject(with: data) as! [[String: Any]]
}

func text(_ c: [String: Any], _ key: String) -> String { c[key] as? String ?? "" }
func number(_ c: [String: Any], _ key: String) -> Double { (c[key] as? NSNumber)?.doubleValue ?? 0 }
func whole(_ c: [String: Any], _ key: String) -> Int64 { (c[key] as? NSNumber)?.int64Value ?? 0 }
func flag(_ c: [String: Any], _ key: String) -> Bool { (c[key] as? NSNumber)?.boolValue ?? false }
func count(_ c: [String: Any], _ key: String) -> UInt32 { UInt32(whole(c, key)) }
func optional(_ c: [String: Any], _ key: String) -> Int64? { (c[key] as? NSNumber)?.int64Value }

/// KeptTooShort -> keptTooShort: the name a Swift enum case has for a fixture variant.
func lowerCamel(_ name: String) -> String {
    guard let first = name.first else { return name }
    return first.lowercased() + name.dropFirst()
}

/// Compare bytes: Swift's == treats differently composed accents as equal.
func expectText(_ c: [String: Any], _ got: String) {
    let expected = c["expected"] as! String
    guard Array(got.utf8) == Array(expected.utf8) else {
        fatalError("\(c["name"]!): \(got) != \(expected)")
    }
}

func expectTexts(_ c: [String: Any], _ got: [String]) {
    let expected = c["expected"] as! [String]
    guard got == expected else { fatalError("\(c["name"]!): \(got) != \(expected)") }
}

func expectFlag(_ c: [String: Any], _ got: Bool) {
    guard got == (c["expected"] as! Bool) else { fatalError("\(c["name"]!): \(got)") }
}

func expectWhole(_ c: [String: Any], _ got: Int64) {
    guard got == (c["expected"] as! NSNumber).int64Value else { fatalError("\(c["name"]!): \(got)") }
}

func expectOptionalWhole(_ c: [String: Any], _ got: Int64?) {
    guard got == optional(c, "expected") else { fatalError("\(c["name"]!): \(String(describing: got))") }
}

func expectSeconds(_ c: [String: Any], _ got: Double?) {
    let expected = c["expected"] as? NSNumber
    switch (got, expected) {
    case (nil, nil):
        return
    case (let got?, let expected?) where abs(got - expected.doubleValue) < 1e-9:
        return
    default:
        fatalError("\(c["name"]!): \(String(describing: got)) != \(String(describing: expected))")
    }
}

/// An outcome or action: the fixture holds the Rust variant name, and any nil is a nil.
func expectName(_ c: [String: Any], _ got: String?) {
    let wanted = (c["expected"] as? String).map(lowerCamel)
    guard got == wanted else {
        fatalError("\(c["name"]!): \(String(describing: got)) != \(String(describing: wanted))")
    }
}

func splitRule(_ c: [String: Any]) -> SplitRule {
    switch text(c, "split_rule") {
    case "Off": return .off
    case "Silence": return .silence(seconds: number(c, "seconds"))
    case "Every": return .every(minutes: number(c, "minutes"))
    case "EveryOrSilence":
        return .everyOrSilence(minutes: number(c, "minutes"), seconds: number(c, "seconds"))
    default: fatalError("\(c["name"]!): unknown split rule")
    }
}

func view(_ c: [String: Any]) -> SplitView {
    let v = c["view"] as! [String: Any]
    return SplitView(
        noteStart: whole(v, "note_start"),
        detectedUpTo: whole(v, "detected_up_to"),
        recordedUpTo: whole(v, "recorded_up_to"),
        lastVoiceEnd: whole(v, "last_voice_end"),
        hasVoice: flag(v, "has_voice"),
        speaking: flag(v, "speaking"),
        rate: Int32(whole(v, "rate"))
    )
}

func passView(_ c: [String: Any]) -> PassView? {
    guard flag(c, "has_pass") else { return nil }
    return PassView(
        heardUpTo: whole(c, "heard_up_to"),
        running: flag(c, "pass_running"),
        finished: flag(c, "pass_finished"),
        stoppable: flag(c, "pass_stoppable"),
        tookMs: count(c, "took_ms")
    )
}

func finalLimits(_ c: [String: Any]) -> FinalLimits {
    guard let l = c["limits"] as? [String: Any] else {
        return FinalLimits(minSeconds: 2.0, maxSeconds: 20.0, timeoutMs: 10_000, minLanguageWords: 4)
    }
    return FinalLimits(
        minSeconds: number(l, "min_seconds"),
        maxSeconds: number(l, "max_seconds"),
        timeoutMs: count(l, "timeout_ms"),
        minLanguageWords: count(l, "min_language_words")
    )
}

func passLimits(_ c: [String: Any]) -> PassLimits {
    let l = c["limits"] as! [String: Any]
    return PassLimits(
        maxSeconds: number(l, "max_seconds"),
        waitBudgetMs: count(l, "wait_budget_ms"),
        audioSecondsPerWallSecond: number(l, "audio_seconds_per_wall_second")
    )
}

func entries(_ c: [String: Any]) -> [WordEntry] {
    (c["entries"] as! [[String: Any]]).map {
        WordEntry(spoken: text($0, "spoken"), written: text($0, "written"))
    }
}

func name(_ outcome: FinalOutcome?) -> String? {
    outcome.map { lowerCamel(String(describing: $0)) }
}

func check(_ c: [String: Any]) {
    switch text(c, "rule") {
    case "clean_transcript":
        expectText(c, cleanTranscript(text: text(c, "text"), seconds: number(c, "seconds")))
    case "is_substantive":
        expectFlag(c, isSubstantive(text: text(c, "text")))
    case "is_only_fillers":
        expectFlag(c, isOnlyFillers(text: text(c, "text")))
    case "is_speech_segment":
        expectFlag(c, isSpeechSegment(text: text(c, "text")))
    case "fillers":
        expectTexts(c, fillers())
    case "correct_words":
        let once = correctWords(text: text(c, "text"), entries: entries(c))
        let twice = correctWords(text: once, entries: entries(c))
        guard Array(twice.utf8) == Array(once.utf8) else {
            fatalError("\(c["name"]!): not idempotent (\(once) -> \(twice))")
        }
        expectText(c, once)
    case "new_words":
        expectTexts(c, newWords(before: text(c, "before"), after: text(c, "after"),
                                known: c["known"] as? [String] ?? []))
    case "final_skip":
        expectName(c, name(finalSkip(seconds: number(c, "seconds"),
                                     liveWords: count(c, "live_words"),
                                     limits: finalLimits(c))))
    case "final_problem":
        expectName(c, name(finalProblem(liveWords: count(c, "live_words"),
                                        finalWords: count(c, "final_words"))))
    case "final_lost_language":
        expectName(c, name(finalLostLanguage(live: text(c, "live"),
                                             finalText: text(c, "final"),
                                             minLanguageWords: count(c, "min_language_words"))))
    case "final_verdict":
        let got = finalVerdict(live: text(c, "live"), finalText: text(c, "final"),
                               liveWords: count(c, "live_words"),
                               finalWords: count(c, "final_words"),
                               limits: finalLimits(c))
        expectName(c, lowerCamel(String(describing: got)))
    case "word_count":
        expectWhole(c, Int64(wordCount(text: text(c, "text"))))
    case "cjk_word_count":
        expectWhole(c, Int64(cjkWordCount(text: text(c, "text"))))
    case "should_split":
        expectFlag(c, shouldSplit(view: view(c), rule: splitRule(c),
                                  pauseSeconds: number(c, "pause_seconds"),
                                  graceSeconds: number(c, "grace_seconds"),
                                  customSeconds: number(c, "custom_seconds")))
    case "seconds_until_split":
        expectSeconds(c, secondsUntilSplit(view: view(c), rule: splitRule(c),
                                           pauseSeconds: number(c, "pause_seconds"),
                                           graceSeconds: number(c, "grace_seconds"),
                                           customSeconds: number(c, "custom_seconds")))
    case "behind_seconds":
        expectWhole(c, behindSeconds(recordedUpTo: whole(c, "recorded_up_to"),
                                     oldestWaitingEnd: optional(c, "oldest_waiting_end"),
                                     rate: Int32(whole(c, "rate")),
                                     noticeSeconds: whole(c, "notice_seconds")))
    case "oldest_waiting":
        expectOptionalWhole(c, oldestWaiting(
            inFlightEnd: optional(c, "in_flight_end"),
            pendingEnds: (c["pending_ends"] as? [NSNumber] ?? []).map { $0.int64Value }))
    case "settled_up_to":
        expectWhole(c, settledUpTo(committedUpTo: whole(c, "committed_up_to"),
                                   detectedUpTo: whole(c, "detected_up_to"),
                                   idle: flag(c, "idle"),
                                   rate: Int32(whole(c, "rate"))))
    case "room_level_db":
        expectSeconds(c, roomLevelDb(blockLevelsDb: (c["block_levels_db"] as! [NSNumber]).map { $0.doubleValue }))
    case "counts_as_talking":
        expectFlag(c, countsAsTalking(hasVoice: flag(c, "has_voice"), seconds: number(c, "seconds"),
                                      levelDb: number(c, "level_db"),
                                      roomDb: (c["room_db"] as? NSNumber)?.doubleValue))
    case "plan_pass":
        let got = planPass(view: view(c), pass: passView(c), limits: passLimits(c),
                           modelBusy: flag(c, "model_busy"), rule: splitRule(c))
        expectName(c, lowerCamel(String(describing: got)))
    default:
        fatalError("\(c["name"]!): unknown rule")
    }
}

var total = 0
for path in CommandLine.arguments.dropFirst() {
    let file = cases(path)
    for c in file { check(c) }
    total += file.count
    print("swift: \(file.count) cases agree (\(path.split(separator: "/").last!))")
}
print("swift: \(total) cases agree")
