//! What the model says when it heard nothing.
//!
//! Asked to transcribe silence, a speech model does not return nothing: it returns
//! `"."`, `"。 。 。"`, `"Yeah."` or `"Thank you."` — the things Parakeet and Whisper
//! emit for noise, measured on real recordings. A note that is only those must not be
//! kept or sent, and a live segment that is only those must not be appended.
//!
//! Three answers, because the three call sites ask different questions:
//!
//! - [`is_substantive`] — one model answer: words, or noise? The second opinion on a
//!   "no speech" note.
//! - [`is_only_fillers`] — a whole note's live text: nothing but the model's answers to
//!   noise? The finish gate that keeps a note empty and never sends it.
//! - [`is_speech_segment`] — audio the voice detector already flagged: looser than
//!   [`is_substantive`], so `"Hi."` and `"No."` stay.
//!
//! What stays native: the decision to ask at all, the silent-peak measurement, the note
//! store and its empty-note deletion, and Coder's separate voice-command fillers (that
//! is command parsing, not transcription).

/// Trimmed from both ends of a piece before the filler lookup, and the split points for
/// a whole note. The apostrophe is deliberately absent: it is part of a word (`"let's"`),
/// not a separator.
const PUNCTUATION: [char; 12] = [
    '.', ',', '!', '?', ';', ':', '…', '，', '。', '！', '？', '、',
];

/// What the model says when there is nothing to hear.
///
/// The Android and splort lists plus the eight extra the Mac heard from Parakeet as whole
/// notes (`"Mm-hmm."`, `"Mm."`, `"Huh."`): the longer list wins because it was measured.
const FILLERS: [&str; 27] = [
    "yeah",
    "yes",
    "thank you",
    "thanks",
    "okay",
    "ok",
    "bye",
    "you",
    "your",
    "hmm",
    "uh",
    "um",
    "oh",
    "ah",
    "mm-hmm",
    "mm hmm",
    "mhm",
    "mm",
    "hm",
    "uh-huh",
    "uh huh",
    "huh",
    "啊",
    "嗯",
    "哎",
    "哦",
    "呃",
];

/// The filler list itself, so an app can show it in a debug screen and the fixtures can
/// pin it. Sorted, lower case.
#[uniffi::export]
pub fn fillers() -> Vec<String> {
    let mut out: Vec<String> = FILLERS.iter().map(|f| (*f).to_owned()).collect();
    out.sort();
    out
}

/// Whether `text` is one of the model's answers to silence, as a whole.
///
/// Trims whitespace and the punctuation above from both ends, lowercases, and asks the
/// list. Internal spaces are kept as written (`"mm hmm"` is an entry, `"mm  hmm"` is
/// not — the model writes one space).
fn is_filler(text: &str) -> bool {
    let trimmed = text.trim().to_lowercase();
    let cleaned = trimmed.trim_matches(|c: char| PUNCTUATION.contains(&c));
    FILLERS.contains(&cleaned)
}

/// One model answer: is it words, or what the model says when it heard nothing?
///
/// At least two letters, and three unless there is a Hanzi among them: two Hanzi carry a
/// word (`"你好"`), two Latin letters usually do not (`"ok"`). Then it must not be a
/// filler, and not a note made only of fillers (`"Thank you. Yeah."`).
///
/// Letters are counted with [`char::is_alphabetic`], which covers Latin, kana and Hangul;
/// Hanzi (U+4E00–U+9FFF) are counted separately. A two-kana or one-syllable Hangul word
/// therefore does not reach the floor: it is treated as noise, as every existing copy
/// treats it. Pinned by fixture; open for the user to change.
#[uniffi::export]
pub fn is_substantive(text: &str) -> bool {
    let letters = text.chars().filter(|c| c.is_alphabetic()).count() as u32;
    let hanzi = text.chars().filter(|c| is_hanzi(*c)).count() as u32;
    if letters < 2 || (letters < 3 && hanzi == 0) {
        return false;
    }
    !is_filler(text) && !is_only_fillers(text)
}

/// A whole note's live text: nothing but the model's answers to noise?
///
/// True when it holds no letters at all (`"."`, `"-"`), or when every piece between the
/// punctuation above is a filler however many there are (`"Thank you."`, `"Yeah. Yeah."`,
/// `"Mm-hmm, okay."`). Unlike [`is_substantive`] it keeps short real words: `"No."` and
/// `"Hi."` are not only fillers, because this decides whether a note recorded by an
/// always-on microphone is kept and sent.
#[uniffi::export]
pub fn is_only_fillers(text: &str) -> bool {
    let trimmed = text.trim();
    if !trimmed.chars().any(|c| c.is_alphabetic()) {
        return true;
    }
    trimmed
        .to_lowercase()
        .split(|c: char| PUNCTUATION.contains(&c))
        .map(str::trim)
        .filter(|piece| !piece.is_empty())
        .all(|piece| FILLERS.contains(&piece))
}

/// A voice-detector-flagged segment committed into a running transcript: worth appending?
///
/// Looser than [`is_substantive`]: a segment is audio the detector already called speech,
/// so a short real word (`"Hi."`, `"Go."`, `"No."`, `"I"`) stays, while the model's exact
/// answers to silence (`"."`, `"Yeah."`, `"Thank you."`, `"Mm-hmm."`) are dropped.
#[uniffi::export]
pub fn is_speech_segment(text: &str) -> bool {
    let trimmed = text.trim();
    if trimmed.is_empty() || !trimmed.chars().any(|c| c.is_alphabetic()) {
        return false;
    }
    !is_filler(trimmed)
}

/// U+4E00–U+9FFF only, as every existing copy counts it: kana and Hangul are letters.
fn is_hanzi(c: char) -> bool {
    (0x4E00..=0x9FFF).contains(&(c as u32))
}
