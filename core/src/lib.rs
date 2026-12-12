//! The rules every VoicePad app has to agree on, written once.
//!
//! Only decisions belong here: text in, text out; numbers in, numbers out. No
//! microphone, files, network, Bluetooth, models or UI — those stay native.

mod transcript_guard;

pub use transcript_guard::{clean_transcript, max_words};

uniffi::setup_scaffolding!();
