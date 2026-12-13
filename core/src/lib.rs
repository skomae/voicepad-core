//! The rules every VoicePad app has to agree on, written once.
//!
//! Only decisions belong here: text in, text out; numbers in, numbers out. No
//! microphone, files, network, Bluetooth, models or UI — those stay native.
//!
//! - `transcript_guard` — a transcript that ran away (repeated loops, impossible speed).
//! - `silence_text` — what the model says when it heard nothing.
//! - `words` — the user's own words, spelled the way they spell them.
//! - `final_pass` — whether the final pass may replace the live text.
//! - `split_timing` — when to start a new note, and how far behind the model is.
//! - `room_noise` — how loud the room is, and whether a short sound stands out of it.

mod final_pass;
mod room_noise;
mod silence_text;
mod split_timing;
mod transcript_guard;
mod words;

pub use final_pass::{
    FinalLimits, FinalOutcome, cjk_word_count, final_lost_language, final_problem, final_skip,
    final_verdict, word_count,
};
pub use room_noise::{counts_as_talking, room_level_db};
pub use silence_text::{fillers, is_only_fillers, is_speech_segment, is_substantive};
pub use split_timing::{
    PassAction, PassLimits, PassView, SplitRule, SplitView, behind_seconds, oldest_waiting,
    plan_pass, seconds_until_split, settled_up_to, should_split,
};
pub use transcript_guard::{clean_transcript, max_words};
pub use words::{WordEntry, correct_words, new_words};

uniffi::setup_scaffolding!();
