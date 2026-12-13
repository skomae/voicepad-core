//! Whether the final pass may replace the live text.
//!
//! A note's whole recording is transcribed again when it ends (Qwen3-ASR). That text is
//! usually better than the live words, and it handles Mandarin and English mixed in one
//! sentence — but it is also a second model, and it can hear nothing, run away, or leave
//! out one of the languages. These are the decisions about trusting it; the model, its
//! timeout, the audio file and the UI strings stay native.
//!
//! Four questions, and the order they are asked in is part of the rule:
//!
//! 1. [`final_skip`] — is this note worth a final pass at all? (too short, too long, or
//!    nothing was heard live)
//! 2. [`final_problem`] — is the final text plausibly the same speech? (nothing, under
//!    half, or over twice the live words)
//! 3. [`final_lost_language`] — did it leave out everything said in one language?
//! 4. [`final_verdict`] — the three in order, for an app that would rather not.
//!
//! The outcome is an enum, never a UI string: the same event is worded differently in
//! every app ("Too slow, skipped" vs "Kept live text: too slow"), so each app maps these
//! names to its own words.

/// Why the final text was not used, or [`FinalOutcome::Polished`] when it was.
///
/// The variants an app produces itself — [`FinalOutcome::KeptNotReady`],
/// [`FinalOutcome::KeptTooSlow`], [`FinalOutcome::KeptFailed`],
/// [`FinalOutcome::KeptBusy`] — are here so one enum covers every path; no function below
/// returns them.
#[derive(uniffi::Enum, Debug, Clone, Copy, PartialEq, Eq)]
pub enum FinalOutcome {
    /// The final pass ran and its text was used.
    Polished,
    /// Nothing was heard live, so there is nothing to improve on.
    KeptNothingHeardLive,
    /// The note was shorter than [`FinalLimits::min_seconds`].
    KeptTooShort,
    /// The note was longer than [`FinalLimits::max_seconds`].
    KeptLongNote,
    /// The model was not loaded yet.
    KeptNotReady,
    /// The final pass missed its wait, so the live text was kept.
    KeptTooSlow,
    /// The final pass failed.
    KeptFailed,
    /// The model was busy with another note.
    KeptBusy,
    /// The final pass returned no words.
    KeptHeardNothing,
    /// The final pass returned under half the live words.
    KeptUnderHalf,
    /// The final pass returned over twice the live words, plus two.
    KeptOverTwice,
    /// The final pass left out everything said in one of the languages.
    KeptLostLanguage,
}

/// The limits, which depend on the device and the model it runs.
#[derive(uniffi::Record, Debug, Clone, Copy)]
pub struct FinalLimits {
    /// Notes shorter than this keep their live text. 2.0 everywhere.
    pub min_seconds: f64,
    /// Longest note worth redoing: 20 s on a phone's CPU, 60 s on its NPU, 25 s on a Mac,
    /// 300 s on Linux.
    pub max_seconds: f64,
    /// Wait before giving up: 10 000 ms on Android, 5 000 ms on a Mac.
    pub timeout_ms: u32,
    /// A language said fewer times than this may be the live model mishearing, so leaving
    /// it out is not "lost". 4 today.
    pub min_language_words: u32,
}

/// Why a note of `seconds` with `live_words` live words is not worth a final pass, or
/// `None` when it is.
#[uniffi::export]
pub fn final_skip(seconds: f64, live_words: u32, limits: FinalLimits) -> Option<FinalOutcome> {
    if live_words == 0 {
        Some(FinalOutcome::KeptNothingHeardLive)
    } else if seconds < limits.min_seconds {
        Some(FinalOutcome::KeptTooShort)
    } else if seconds > limits.max_seconds {
        Some(FinalOutcome::KeptLongNote)
    } else {
        None
    }
}

/// Why the final transcript cannot be trusted over the live one, or `None` when it can.
///
/// Counts go in, not text, so an app may keep its own tokenizer for Latin.
#[uniffi::export]
pub fn final_problem(live_words: u32, final_words: u32) -> Option<FinalOutcome> {
    let live = u64::from(live_words);
    let last = u64::from(final_words);
    if final_words == 0 {
        Some(FinalOutcome::KeptHeardNothing)
    } else if last * 2 < live {
        Some(FinalOutcome::KeptUnderHalf)
    } else if last > live * 2 + 2 {
        Some(FinalOutcome::KeptOverTwice)
    } else {
        None
    }
}

/// Why the final text cannot replace the live one because a language went missing, or
/// `None` when it can.
///
/// Someone changing language part-way is exactly what the word-count ratio in
/// [`final_problem`] misses when the missing part is the shorter one. For each of the two
/// counts — CJK and everything else — a language counts as lost when the live text had at
/// least `min_language_words` of it and the final text has under a quarter. Text goes in
/// because the ratio is per script and every platform can classify Unicode scripts.
#[uniffi::export]
pub fn final_lost_language(
    live: &str,
    final_text: &str,
    min_language_words: u32,
) -> Option<FinalOutcome> {
    let live_cjk = cjk_word_count(live);
    let final_cjk = cjk_word_count(final_text);
    let live_other = word_count(live).saturating_sub(live_cjk);
    let final_other = word_count(final_text).saturating_sub(final_cjk);
    let lost = |live: u32, final_text: u32| {
        live >= min_language_words && u64::from(final_text) * 4 < u64::from(live)
    };
    if lost(live_cjk, final_cjk) || lost(live_other, final_other) {
        Some(FinalOutcome::KeptLostLanguage)
    } else {
        None
    }
}

/// The whole decision, in order: nothing heard live → problem → lost language →
/// [`FinalOutcome::Polished`].
///
/// The duration checks in [`final_skip`] are not part of this: the note's length is not
/// passed, so an app that wants "too short" and "long note" (it should) asks
/// [`final_skip`] first and only then asks for a verdict.
#[uniffi::export]
pub fn final_verdict(
    live: &str,
    final_text: &str,
    live_words: u32,
    final_words: u32,
    limits: FinalLimits,
) -> FinalOutcome {
    if live_words == 0 {
        return FinalOutcome::KeptNothingHeardLive;
    }
    if let Some(outcome) = final_problem(live_words, final_words) {
        return outcome;
    }
    if let Some(outcome) = final_lost_language(live, final_text, limits.min_language_words) {
        return outcome;
    }
    FinalOutcome::Polished
}

/// Words in `text`, counting each Chinese character, kana and Hangul syllable as one, so
/// Mandarin and English compare on the same footing.
///
/// Chinese has no spaces and an average word is about 1.5 characters, which is close
/// enough for the ratios above. `"don't"`, `"e-mail"` and `"3.5"` stay one word.
#[uniffi::export]
pub fn word_count(text: &str) -> u32 {
    let mut count: u32 = 0;
    let mut in_word = false;
    for c in text.chars() {
        if is_cjk(c) {
            count = count.saturating_add(1);
            in_word = false;
        } else if c.is_alphanumeric() {
            if !in_word {
                count = count.saturating_add(1);
            }
            in_word = true;
        } else if matches!(c, '\'' | '’' | '-' | '.') && in_word {
            // Nothing: the word carries on.
        } else {
            in_word = false;
        }
    }
    count
}

/// Chinese characters, kana and Hangul syllables in `text`, one each: the CJK half of
/// [`word_count`], for an app that counts Latin words with its own tokenizer.
#[uniffi::export]
pub fn cjk_word_count(text: &str) -> u32 {
    text.chars()
        .filter(|c| is_cjk(*c))
        .count()
        .try_into()
        .unwrap_or(u32::MAX)
}

/// Han, Hiragana, Katakana and Hangul, as Android's `Character.UnicodeScript` check has
/// them. Deliberately wider than the Hanzi count in `silence_text`: kana is a word
/// (it is a syllable), while a two-kana answer to silence is not.
fn is_cjk(c: char) -> bool {
    let cp = c as u32;
    matches!(cp,
        0x2E80..=0x2EFF     // CJK radicals supplement
        | 0x3005 | 0x3007   // iteration marks
        | 0x3021..=0x3029   // Hangzhou numerals
        | 0x3038..=0x303B
        | 0x3400..=0x4DBF   // Han, extension A
        | 0x4E00..=0x9FFF   // Han
        | 0xF900..=0xFAFF   // Han, compatibility
        | 0x20000..=0x2FA1F // Han, extensions B onward
        | 0x3040..=0x309F   // Hiragana
        | 0x1B001..=0x1B11F // Hiragana, archaic
        | 0x30A0..=0x30FF   // Katakana
        | 0x31F0..=0x31FF   // Katakana, phonetic extensions
        | 0xFF66..=0xFF9D   // Katakana, halfwidth
        | 0x1B000           // Katakana, archaic
        | 0x1100..=0x11FF   // Hangul, Jamo
        | 0x3130..=0x318F   // Hangul, compatibility Jamo
        | 0xA960..=0xA97F   // Hangul, Jamo extended A
        | 0xAC00..=0xD7AF   // Hangul, syllables
        | 0xD7B0..=0xD7FF   // Hangul, Jamo extended B
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn huge_counts_do_not_overflow() {
        assert_eq!(final_problem(u32::MAX, u32::MAX), None);
        assert_eq!(
            final_problem(0, u32::MAX),
            Some(FinalOutcome::KeptOverTwice)
        );
        // Nothing heard live is `final_verdict`'s first branch, not a ratio problem.
        assert_eq!(final_problem(0, 1), None);
        assert_eq!(
            final_problem(u32::MAX, 0),
            Some(FinalOutcome::KeptHeardNothing)
        );
        assert_eq!(
            final_lost_language("你好 世界 再见 大家", "", 4),
            Some(FinalOutcome::KeptLostLanguage)
        );
    }

    #[test]
    fn kana_and_hangul_count_as_one_word_each() {
        assert_eq!(word_count("これは"), 3);
        assert_eq!(cjk_word_count("これは"), 3);
        assert_eq!(cjk_word_count("한국어"), 3);
        assert_eq!(word_count("don't e-mail 3.5"), 3);
    }
}
