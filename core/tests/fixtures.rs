//! Rust against the same fixtures every binding is checked with.

use serde::Deserialize;

#[derive(Deserialize)]
struct Case {
    name: String,
    text: String,
    seconds: f64,
    expected: String,
}

#[test]
fn transcript_guard() {
    let cases: Vec<Case> =
        serde_json::from_str(include_str!("../../fixtures/transcript_guard.json")).unwrap();
    assert!(!cases.is_empty());
    for c in cases {
        assert_eq!(
            voicepad_core::clean_transcript(&c.text, c.seconds),
            c.expected,
            "{}",
            c.name
        );
    }
}

#[test]
fn odd_durations_never_panic() {
    assert_eq!(voicepad_core::max_words(5.0), 38);
    assert_eq!(voicepad_core::max_words(-1.0), 6);
    assert_eq!(voicepad_core::max_words(f64::NAN), 6);
    assert_eq!(voicepad_core::max_words(f64::INFINITY), u32::MAX);
}
