//! Catches a transcript that ran away.
//!
//! Asked for five seconds of audio, a model can return two hundred words: a decoder
//! loop ("some use of some use of…") that keeps emitting until a limit stops it.
//!
//! Two rules, both conservative, because dropping a real word is worse than keeping
//! a wrong one:
//!
//! - **Rate**: keep only as many words as the fastest plausible speaker could have
//!   produced in that much audio, and drop the tail.
//! - **Loop**: a phrase of 4–12 words repeated immediately after itself is kept
//!   once. Shorter repeats are real speech ("no no no").

/// Words per second no human reaches. Fast talkers manage about five; the rest is
/// room for a model splitting one word into two.
const MAX_WORDS_PER_SECOND: f64 = 6.5;
/// Slack on top of the rate, so a short fast utterance is never cut.
const WORD_MARGIN: u32 = 6;
const MIN_REPEATED_WORDS: usize = 4;
const MAX_REPEATED_WORDS: usize = 12;

/// The most words `seconds` of audio can plausibly hold.
#[uniffi::export]
pub fn max_words(seconds: f64) -> u32 {
    // `as` saturates and sends NaN to 0, so no input can panic across the FFI.
    ((seconds.max(0.0) * MAX_WORDS_PER_SECOND) as u32).saturating_add(WORD_MARGIN)
}

/// `text` as it should be kept: loops collapsed, runaway tail cut, and anything else
/// returned exactly as it arrived, including its whitespace.
///
/// Words are separated by Unicode whitespace, so U+3000 and no-break spaces count.
/// Chinese and Japanese written without spaces are left alone: there is no word count
/// to judge them by. Accents are compared as written, without normalising.
#[uniffi::export]
pub fn clean_transcript(text: &str, seconds: f64) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    if words.len() < MIN_REPEATED_WORDS {
        return text.to_owned();
    }
    let mut kept = collapse_loops(&words);
    kept.truncate(max_words(seconds) as usize);
    if kept.len() == words.len() {
        return text.to_owned();
    }
    kept.join(" ")
}

/// Drops a phrase that repeats itself back to back, keeping the first copy and
/// whatever follows the last.
fn collapse_loops<'a>(words: &[&'a str]) -> Vec<&'a str> {
    let mut out: Vec<&str> = Vec::with_capacity(words.len());
    let mut rest = words;
    while let Some((first, tail)) = rest.split_first() {
        let longest = MAX_REPEATED_WORDS.min(out.len()).min(rest.len());
        match (MIN_REPEATED_WORDS..=longest)
            .rev()
            .find(|&n| out.ends_with(&rest[..n]))
        {
            Some(n) => rest = &rest[n..],
            None => {
                out.push(first);
                rest = tail;
            }
        }
    }
    out
}
