//! How loud the room is when nobody talks, and whether a short sound stands out of it.
//!
//! Each app measures its own audio and passes levels in: the mean-square level of every
//! 50 ms block, in dBFS, for the last 30 s or so. A fixed level cannot do this job, because
//! one microphone's quiet room is another's speech.
//!
//! **Never drop or gate audio with these rules.** Linux gated on a noise floor and took it
//! out again because it cut quiet speech, and real words were measured only 3 to 5 dB over
//! the room on a Mac. The only thing decided here is whether a sound holds off the end of a
//! note; its text is transcribed either way.

/// Blocks needed before the room's level means anything: 3 s of 50 ms blocks.
const MIN_BLOCKS: usize = 60;

/// Sounds longer than this always count: the detector has heard enough to be sure. Four
/// steps of a detector that works in 0.256 s windows, and a little over.
const MAX_FAINT_SECONDS: f64 = 1.1;

/// A steady room averages about 3 dB over its own 10th percentile, so a sound has to be
/// this far over it to stand out.
const FAINT_MARGIN_DB: f64 = 6.0;

/// The room's own level in dBFS: the 10th percentile of `block_levels_db`, as in Android's
/// `MicMeter`. `None` until about 3 s has been heard. Order does not matter, and levels that
/// are not numbers are ignored.
#[uniffi::export]
pub fn room_level_db(block_levels_db: Vec<f64>) -> Option<f64> {
    let mut levels: Vec<f64> = block_levels_db
        .into_iter()
        .filter(|l| !l.is_nan())
        .collect();
    if levels.len() < MIN_BLOCKS {
        return None;
    }
    levels.sort_by(f64::total_cmp);
    Some(levels[levels.len() / 10])
}

/// Whether a sound the voice detector found counts as someone talking, and so holds off the
/// end of the note. `level_db` is the sound's mean-square level.
///
/// Before anything has been said (`has_voice` false) every sound counts: a quiet "yes" that
/// opens a note must not be lost. An unknown room (`None`) never makes a sound faint.
#[uniffi::export]
pub fn counts_as_talking(
    has_voice: bool,
    seconds: f64,
    level_db: f64,
    room_db: Option<f64>,
) -> bool {
    let Some(room) = room_db else {
        return true;
    };
    let faint = seconds <= MAX_FAINT_SECONDS && level_db - room < FAINT_MARGIN_DB;
    !has_voice || !faint
}
