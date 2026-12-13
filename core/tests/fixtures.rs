//! Rust against the same fixtures every binding is checked with.
//!
//! One test per rule, each reading its own file in `fixtures/`. The fixtures are the spec:
//! written from what the existing per-app copies do and from the disagreements settled
//! between them, not from this code.

use serde::Deserialize;
use serde_json::Value;
use voicepad_core::{
    FinalLimits, FinalOutcome, PassAction, PassLimits, PassView, SplitRule, SplitView, WordEntry,
    behind_seconds, cjk_word_count, clean_transcript, correct_words, counts_as_talking, fillers,
    final_lost_language, final_problem, final_skip, final_verdict, is_only_fillers,
    is_speech_segment, is_substantive, max_words, new_words, oldest_waiting, plan_pass,
    room_level_db, seconds_until_split, settled_up_to, should_split, word_count,
};

fn read<T: for<'de> Deserialize<'de>>(file: &str) -> Vec<T> {
    let path = format!("{}/../fixtures/{file}", env!("CARGO_MANIFEST_DIR"));
    let text = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{path}: {e}"));
    let cases: Vec<T> = serde_json::from_str(&text).unwrap_or_else(|e| panic!("{file}: {e}"));
    assert!(!cases.is_empty(), "{file} holds no cases");
    cases
}

/// The name a fixture uses for an outcome: the enum variant, never a UI string.
fn outcome_name(outcome: FinalOutcome) -> String {
    format!("{outcome:?}")
}

fn action_name(action: PassAction) -> String {
    format!("{action:?}")
}

// ----------------------------------------------------------------- 3a guard

#[derive(Deserialize)]
struct GuardCase {
    name: String,
    text: String,
    seconds: f64,
    expected: String,
}

#[test]
fn transcript_guard_matches_its_fixtures() {
    for c in read::<GuardCase>("transcript_guard.json") {
        assert_eq!(
            clean_transcript(&c.text, c.seconds),
            c.expected,
            "{}",
            c.name
        );
    }
}

#[test]
fn odd_durations_never_panic() {
    assert_eq!(max_words(5.0), 38);
    assert_eq!(max_words(-1.0), 6);
    assert_eq!(max_words(f64::NAN), 6);
    assert_eq!(max_words(f64::INFINITY), u32::MAX);
}

// ---------------------------------------------------------------- 3b silence text

#[derive(Deserialize)]
struct SilenceCase {
    name: String,
    rule: String,
    #[serde(default)]
    text: String,
    expected: Value,
}

#[test]
fn silence_text_matches_its_fixtures() {
    for c in read::<SilenceCase>("silence_text.json") {
        let got = match c.rule.as_str() {
            "is_substantive" => Value::Bool(is_substantive(&c.text)),
            "is_only_fillers" => Value::Bool(is_only_fillers(&c.text)),
            "is_speech_segment" => Value::Bool(is_speech_segment(&c.text)),
            "fillers" => serde_json::to_value(fillers()).unwrap(),
            other => panic!("{}: unknown rule {other}", c.name),
        };
        assert_eq!(got, c.expected, "{}", c.name);
    }
}

// ------------------------------------------------------------------------ 7 words

#[derive(Deserialize)]
struct EntryJson {
    spoken: String,
    written: String,
}

#[derive(Deserialize)]
struct WordCase {
    name: String,
    rule: String,
    #[serde(default)]
    text: String,
    #[serde(default)]
    entries: Vec<EntryJson>,
    #[serde(default)]
    before: String,
    #[serde(default)]
    after: String,
    #[serde(default)]
    known: Vec<String>,
    expected: Value,
}

impl WordCase {
    fn entries(&self) -> Vec<WordEntry> {
        self.entries
            .iter()
            .map(|e| WordEntry {
                spoken: e.spoken.clone(),
                written: e.written.clone(),
            })
            .collect()
    }
}

#[test]
fn words_matches_its_fixtures() {
    for c in read::<WordCase>("words.json") {
        match c.rule.as_str() {
            "correct_words" => {
                let entries = c.entries();
                let once = correct_words(&c.text, entries.clone());
                assert_eq!(once, c.expected.as_str().unwrap(), "{}", c.name);
                // Idempotent: applying it to its own output changes nothing.
                assert_eq!(correct_words(&once, entries), once, "{} (twice)", c.name);
            }
            "new_words" => {
                let got =
                    serde_json::to_value(new_words(&c.before, &c.after, c.known.clone())).unwrap();
                assert_eq!(got, c.expected, "{}", c.name);
            }
            other => panic!("{}: unknown rule {other}", c.name),
        }
    }
}

// ------------------------------------------------------------------ 6 final pass

#[derive(Deserialize, Clone, Copy)]
struct LimitsJson {
    min_seconds: f64,
    max_seconds: f64,
    timeout_ms: u32,
    min_language_words: u32,
}

impl From<LimitsJson> for FinalLimits {
    fn from(l: LimitsJson) -> Self {
        FinalLimits {
            min_seconds: l.min_seconds,
            max_seconds: l.max_seconds,
            timeout_ms: l.timeout_ms,
            min_language_words: l.min_language_words,
        }
    }
}

#[derive(Deserialize)]
struct FinalCase {
    name: String,
    rule: String,
    #[serde(default)]
    text: String,
    #[serde(default)]
    seconds: f64,
    #[serde(default)]
    live: String,
    #[serde(default, rename = "final")]
    final_text: String,
    #[serde(default)]
    live_words: u32,
    #[serde(default)]
    final_words: u32,
    #[serde(default)]
    min_language_words: u32,
    #[serde(default)]
    limits: Option<LimitsJson>,
    expected: Value,
}

const LIMITS: LimitsJson = LimitsJson {
    min_seconds: 2.0,
    max_seconds: 20.0,
    timeout_ms: 10_000,
    min_language_words: 4,
};

#[test]
fn final_pass_matches_its_fixtures() {
    for c in read::<FinalCase>("final_pass.json") {
        let expected = c.expected.as_str().map(str::to_owned);
        let got: Option<String> = match c.rule.as_str() {
            "final_skip" => final_skip(c.seconds, c.live_words, c.limits.unwrap_or(LIMITS).into())
                .map(outcome_name),
            "final_problem" => final_problem(c.live_words, c.final_words).map(outcome_name),
            "final_lost_language" => {
                final_lost_language(&c.live, &c.final_text, c.min_language_words).map(outcome_name)
            }
            "final_verdict" => Some(outcome_name(final_verdict(
                &c.live,
                &c.final_text,
                c.live_words,
                c.final_words,
                c.limits.unwrap().into(),
            ))),
            "word_count" => {
                let got = word_count(&c.text);
                assert_eq!(got, c.expected.as_u64().unwrap() as u32, "{}", c.name);
                continue;
            }
            "cjk_word_count" => {
                let got = cjk_word_count(&c.text);
                assert_eq!(got, c.expected.as_u64().unwrap() as u32, "{}", c.name);
                continue;
            }
            other => panic!("{}: unknown rule {other}", c.name),
        };
        assert_eq!(got, expected, "{}", c.name);
    }
}

// --------------------------------------------------------------- 4 split timing

#[derive(Deserialize, Clone, Copy)]
struct ViewJson {
    note_start: i64,
    detected_up_to: i64,
    recorded_up_to: i64,
    last_voice_end: i64,
    has_voice: bool,
    speaking: bool,
    rate: i32,
}

impl From<ViewJson> for SplitView {
    fn from(v: ViewJson) -> Self {
        SplitView {
            note_start: v.note_start,
            detected_up_to: v.detected_up_to,
            recorded_up_to: v.recorded_up_to,
            last_voice_end: v.last_voice_end,
            has_voice: v.has_voice,
            speaking: v.speaking,
            rate: v.rate,
        }
    }
}

#[derive(Deserialize, Clone, Copy)]
struct PassLimitsJson {
    max_seconds: f64,
    wait_budget_ms: u32,
    audio_seconds_per_wall_second: f64,
}

impl From<PassLimitsJson> for PassLimits {
    fn from(l: PassLimitsJson) -> Self {
        PassLimits {
            max_seconds: l.max_seconds,
            wait_budget_ms: l.wait_budget_ms,
            audio_seconds_per_wall_second: l.audio_seconds_per_wall_second,
        }
    }
}

#[derive(Deserialize)]
struct SplitCase {
    name: String,
    rule: String,
    #[serde(default)]
    view: Option<ViewJson>,
    #[serde(default)]
    split_rule: String,
    #[serde(default)]
    seconds: f64,
    #[serde(default)]
    minutes: f64,
    #[serde(default)]
    pause_seconds: f64,
    #[serde(default)]
    grace_seconds: f64,
    #[serde(default)]
    custom_seconds: f64,
    #[serde(default)]
    recorded_up_to: i64,
    #[serde(default)]
    oldest_waiting_end: Option<i64>,
    #[serde(default)]
    in_flight_end: Option<i64>,
    #[serde(default)]
    pending_ends: Vec<i64>,
    #[serde(default)]
    rate: i32,
    #[serde(default)]
    notice_seconds: i64,
    #[serde(default)]
    committed_up_to: i64,
    #[serde(default)]
    detected_up_to: i64,
    #[serde(default)]
    idle: bool,
    #[serde(default)]
    has_pass: bool,
    #[serde(default)]
    pass_running: bool,
    #[serde(default)]
    pass_finished: bool,
    #[serde(default)]
    pass_stoppable: bool,
    #[serde(default)]
    heard_up_to: i64,
    #[serde(default)]
    took_ms: u32,
    #[serde(default)]
    model_busy: bool,
    #[serde(default)]
    limits: Option<PassLimitsJson>,
    expected: Value,
}

impl SplitCase {
    fn split_rule(&self) -> SplitRule {
        match self.split_rule.as_str() {
            "Off" => SplitRule::Off,
            "Silence" => SplitRule::Silence {
                seconds: self.seconds,
            },
            "Every" => SplitRule::Every {
                minutes: self.minutes,
            },
            "EveryOrSilence" => SplitRule::EveryOrSilence {
                minutes: self.minutes,
                seconds: self.seconds,
            },
            other => panic!("{}: unknown split rule {other}", self.name),
        }
    }
}

#[test]
fn split_timing_matches_its_fixtures() {
    for c in read::<SplitCase>("split_timing.json") {
        match c.rule.as_str() {
            "should_split" => {
                let got = should_split(
                    c.view.unwrap().into(),
                    c.split_rule(),
                    c.pause_seconds,
                    c.grace_seconds,
                    c.custom_seconds,
                );
                assert_eq!(Value::Bool(got), c.expected, "{}", c.name);
            }
            "seconds_until_split" => {
                let got = seconds_until_split(
                    c.view.unwrap().into(),
                    c.split_rule(),
                    c.pause_seconds,
                    c.grace_seconds,
                    c.custom_seconds,
                );
                let expected = c.expected.as_f64();
                match (got, expected) {
                    (None, None) => {}
                    (Some(got), Some(expected)) => {
                        assert!(
                            (got - expected).abs() < 1e-9,
                            "{}: {got} != {expected}",
                            c.name
                        )
                    }
                    _ => panic!("{}: {got:?} != {expected:?}", c.name),
                }
            }
            "behind_seconds" => {
                let got = behind_seconds(
                    c.recorded_up_to,
                    c.oldest_waiting_end,
                    c.rate,
                    c.notice_seconds,
                );
                assert_eq!(Value::from(got), c.expected, "{}", c.name);
            }
            "oldest_waiting" => {
                let got =
                    serde_json::to_value(oldest_waiting(c.in_flight_end, c.pending_ends.clone()))
                        .unwrap();
                assert_eq!(got, c.expected, "{}", c.name);
            }
            "settled_up_to" => {
                let got = settled_up_to(c.committed_up_to, c.detected_up_to, c.idle, c.rate);
                assert_eq!(Value::from(got), c.expected, "{}", c.name);
            }
            "plan_pass" => {
                let pass = c.has_pass.then_some(PassView {
                    heard_up_to: c.heard_up_to,
                    running: c.pass_running,
                    finished: c.pass_finished,
                    stoppable: c.pass_stoppable,
                    took_ms: c.took_ms,
                });
                let got = plan_pass(
                    c.view.unwrap().into(),
                    pass,
                    c.limits.unwrap().into(),
                    c.model_busy,
                    c.split_rule(),
                );
                assert_eq!(Value::from(action_name(got)), c.expected, "{}", c.name);
            }
            other => panic!("{}: unknown rule {other}", c.name),
        }
    }
}

// ------------------------------------------------------------------- room noise

#[derive(Deserialize)]
struct RoomCase {
    name: String,
    rule: String,
    #[serde(default)]
    block_levels_db: Vec<f64>,
    #[serde(default)]
    has_voice: bool,
    #[serde(default)]
    seconds: f64,
    #[serde(default)]
    level_db: f64,
    #[serde(default)]
    room_db: Option<f64>,
    expected: Value,
}

#[test]
fn room_noise_matches_its_fixtures() {
    for c in read::<RoomCase>("room_noise.json") {
        let got = match c.rule.as_str() {
            "room_level_db" => serde_json::to_value(room_level_db(c.block_levels_db)).unwrap(),
            "counts_as_talking" => Value::Bool(counts_as_talking(
                c.has_voice,
                c.seconds,
                c.level_db,
                c.room_db,
            )),
            other => panic!("{}: unknown rule {other}", c.name),
        };
        assert_eq!(got, c.expected, "{}", c.name);
    }
}

#[test]
fn odd_levels_never_panic() {
    let mut levels = vec![f64::NAN; 100];
    assert_eq!(room_level_db(levels.clone()), None);
    levels.extend([f64::NEG_INFINITY; 60]);
    assert_eq!(room_level_db(levels), Some(f64::NEG_INFINITY));
    assert!(counts_as_talking(true, 0.5, f64::NAN, Some(-40.0)));
    assert!(counts_as_talking(true, f64::NAN, -40.0, Some(-40.0)));
}
