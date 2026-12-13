//! When to start a new note, and how far behind the model is.
//!
//! Three plain rules over sample positions: numbers in, decisions out. Each app owns its
//! voice detector, its audio buffer and its model.
//!
//! 1. [`should_split`] / [`seconds_until_split`] — the auto-split decision and its
//!    countdown.
//! 2. [`behind_seconds`] / [`oldest_waiting`] / [`settled_up_to`] — how far behind the
//!    recogniser is, the one number that tells a quiet room from a stalled model.
//! 3. [`plan_pass`] — whether to start the final pass early, at a pause.
//!
//! **The rule that matters most.** `should_split` decides from `detected_up_to` — how far
//! the detector has *listened* — and refuses to split at all while the model is more than
//! one tick behind the recorder. Deciding from `recorded_up_to` after awaiting a model call
//! is the bug PR #136 fixed on Android: with a slow 6 s call, 100 s recorded, 94 s heard,
//! last voice at 93.5 s and a 3 s rule, the recorded measure computes 6.5 s of silence and
//! splits mid-sentence. Making the guard part of the shared rule is what stops a new app
//! reintroducing it.

/// How late a tick may be, in seconds. One tick of lag is normal — the detector is fed at
/// the same cadence as the audio — and more means the model has not heard audio the
/// recorder has, so the silence in front of `last_voice_end` is not known to be silence.
const TICK_SECONDS: f64 = 1.2;

/// Shortest note worth transcribing early: below this the live text arrives on its own.
const MIN_EARLY_SECONDS: f64 = 2.0;

/// When to start a new note while recording.
#[derive(uniffi::Enum, Debug, Clone, Copy, PartialEq)]
pub enum SplitRule {
    /// Never split automatically.
    Off,
    /// After this many seconds of silence. 0 never splits.
    Silence { seconds: f64 },
    /// At the first pause of at least `pause_seconds` after every `minutes`, or regardless
    /// once `grace_seconds` have passed over the interval.
    Every { minutes: f64 },
    /// Either of the two.
    EveryOrSilence { minutes: f64, seconds: f64 },
}

/// Everything the split decision needs, in samples at `rate`.
#[derive(uniffi::Record, Debug, Clone, Copy)]
pub struct SplitView {
    /// Where the current note began.
    pub note_start: i64,
    /// How far the voice detector has listened — deliberately not how far the recording
    /// has got, because audio the detector has not heard may be speech.
    pub detected_up_to: i64,
    /// How far the recorder has got. Only used to notice that the detector is behind.
    pub recorded_up_to: i64,
    /// Last moment speech was heard in this note. Meaningless unless `has_voice`.
    pub last_voice_end: i64,
    /// Whether anything has been said in this note yet.
    pub has_voice: bool,
    /// Whether the detector hears speech right now.
    pub speaking: bool,
    /// Samples per second. Zero or negative means the view is not usable.
    pub rate: i32,
}

/// Whether to split now.
///
/// `pause_seconds` and `grace_seconds` are the every-N rule's (0.7 and 60 today);
/// `custom_seconds` overrides a [`SplitRule::Silence`] length and 0 means "as the rule
/// says".
#[uniffi::export]
pub fn should_split(
    view: SplitView,
    rule: SplitRule,
    pause_seconds: f64,
    grace_seconds: f64,
    custom_seconds: f64,
) -> bool {
    if !view.has_voice || view.rate <= 0 {
        return false;
    }
    if detector_behind(view) {
        return false;
    }
    let silence = silence_seconds(rule, custom_seconds);
    let since_note = seconds(
        view.detected_up_to.saturating_sub(view.note_start),
        view.rate,
    );
    let pause = pause_seconds_after_voice(view);
    match rule {
        SplitRule::Off => false,
        SplitRule::Silence { .. } => silence > 0.0 && !view.speaking && pause >= silence,
        SplitRule::Every { minutes } => every_fires(
            minutes,
            since_note,
            pause,
            view.speaking,
            pause_seconds,
            grace_seconds,
        ),
        SplitRule::EveryOrSilence { minutes, .. } => {
            (silence > 0.0 && !view.speaking && pause >= silence)
                || every_fires(
                    minutes,
                    since_note,
                    pause,
                    view.speaking,
                    pause_seconds,
                    grace_seconds,
                )
        }
    }
}

/// How many seconds are left before [`should_split`] turns true, for a countdown that
/// drains. `None` when nothing is counting down: splitting is off, nothing has been said
/// yet, the model is a tick or more behind, or (at a silence) someone is talking.
#[uniffi::export]
pub fn seconds_until_split(
    view: SplitView,
    rule: SplitRule,
    pause_seconds: f64,
    grace_seconds: f64,
    custom_seconds: f64,
) -> Option<f64> {
    if !view.has_voice || view.rate <= 0 || detector_behind(view) {
        return None;
    }
    if should_split(view, rule, pause_seconds, grace_seconds, custom_seconds) {
        return Some(0.0);
    }
    let silence = silence_seconds(rule, custom_seconds);
    let since_note = seconds(
        view.detected_up_to.saturating_sub(view.note_start),
        view.rate,
    );
    let pause = pause_seconds_after_voice(view);
    match rule {
        SplitRule::Off => None,
        SplitRule::Silence { .. } => {
            (silence > 0.0 && !view.speaking).then(|| (silence - pause).max(0.0))
        }
        SplitRule::Every { minutes } => Some(every_seconds_left(
            minutes,
            since_note,
            pause,
            view.speaking,
            pause_seconds,
            grace_seconds,
        )),
        SplitRule::EveryOrSilence { minutes, .. } => {
            let every = every_seconds_left(
                minutes,
                since_note,
                pause,
                view.speaking,
                pause_seconds,
                grace_seconds,
            );
            let by_silence = (silence > 0.0 && !view.speaking).then(|| (silence - pause).max(0.0));
            Some(match by_silence {
                Some(by_silence) => by_silence.min(every),
                None => every,
            })
        }
    }
}

/// Seconds of finished speech waiting for a model call, or 0 while the recogniser keeps
/// up. `oldest_waiting_end` is where the oldest waiting utterance ended, or `None` when
/// nothing waits.
///
/// Anything below `notice_seconds` is not backlog: a model may batch fifteen seconds
/// before it decodes, and that must not read as "behind".
#[uniffi::export]
pub fn behind_seconds(
    recorded_up_to: i64,
    oldest_waiting_end: Option<i64>,
    rate: i32,
    notice_seconds: i64,
) -> i64 {
    let Some(oldest) = oldest_waiting_end else {
        return 0;
    };
    if rate <= 0 {
        return 0;
    }
    let waiting = recorded_up_to.saturating_sub(oldest);
    if waiting <= 0 {
        return 0;
    }
    let seconds = waiting / i64::from(rate);
    if seconds < notice_seconds { 0 } else { seconds }
}

/// Where the oldest speech still waiting for a model call began, counting a call in flight
/// as waiting: while a call runs, the utterance it is inside has left the pending queue,
/// and a stalled call is exactly what this number exists to show.
#[uniffi::export]
pub fn oldest_waiting(in_flight_end: Option<i64>, pending_ends: Vec<i64>) -> Option<i64> {
    in_flight_end.into_iter().chain(pending_ends).min()
}

/// The position up to which nothing is left to transcribe.
///
/// Quiet needs no text, so it counts as done: otherwise ten quiet minutes look like a
/// model ten minutes behind and an app turns live text off for the rest of the note. The
/// detector also confirms speech a moment after it starts, so the last two seconds are not
/// counted as settled.
#[uniffi::export]
pub fn settled_up_to(committed_up_to: i64, detected_up_to: i64, idle: bool, rate: i32) -> i64 {
    if !idle || rate <= 0 {
        return committed_up_to;
    }
    committed_up_to.max(detected_up_to.saturating_sub(2 * i64::from(rate)))
}

/// A final pass in flight, or the last one.
#[derive(uniffi::Record, Debug, Clone, Copy)]
pub struct PassView {
    /// How far the pass has transcribed.
    pub heard_up_to: i64,
    pub running: bool,
    pub finished: bool,
    /// Whether the model can be stopped part-way. Android's cannot.
    pub stoppable: bool,
    /// How long the pass took, for measuring speed. Unused today, kept for the planner's
    /// own instrumentation.
    pub took_ms: u32,
}

/// The device's limits, measured rather than assumed.
#[derive(uniffi::Record, Debug, Clone, Copy)]
pub struct PassLimits {
    /// Longest audio worth transcribing in one pass: 20 s phone CPU, 60 s phone NPU, 25 s
    /// Mac.
    pub max_seconds: f64,
    /// How long an app will wait for a pass at the split: 10 000 ms Android, 5 000 ms Mac.
    pub wait_budget_ms: u32,
    /// Audio seconds transcribed per wall second, measured from the last pass.
    pub audio_seconds_per_wall_second: f64,
}

/// What to do about the final pass at this pause.
///
/// There is deliberately no "join": joining pieces lost a Mandarin sentence, and Android
/// today redoes the whole note. An app cannot silently start joining.
#[derive(uniffi::Enum, Debug, Clone, Copy, PartialEq, Eq)]
pub enum PassAction {
    /// Transcribe the whole note now.
    StartEarly,
    /// A pass for this exact pause is already in flight.
    KeepRunning,
    /// It covers everything said: use it, do not run again.
    Take,
    /// More was said: stop it, forget it, start over at the next pause.
    StopAndRestart,
    /// Not stoppable: keep it, but do not wait for it at the split.
    LetItFinish,
    /// The model is busy with another note: keep live text, retry next tick.
    WaitForModel,
    Nothing,
}

/// What to do at this pause, given the pass that exists (if any).
///
/// The order below is the rule and the fixtures pin it:
///
/// split off → nothing; speaking → stop and restart a pass, else nothing; nothing said yet
/// → nothing; a pass covering exactly what was said → take it if finished, keep it if
/// running; a running pass while the model is busy with another note → keep it (or let it
/// finish when it cannot be stopped, rather than spend a stop that buys nothing); any other
/// pass → stop and restart; no pass and the model busy → wait for the model; too short, too
/// long or nothing heard → nothing; a predicted pass longer than the wait budget → nothing;
/// else start early.
///
/// "The live editor is open" and "the live text is empty" are native state, so they are
/// not part of this decision: an app that has either does not call the planner.
#[uniffi::export]
pub fn plan_pass(
    view: SplitView,
    pass: Option<PassView>,
    limits: PassLimits,
    model_busy: bool,
    rule: SplitRule,
) -> PassAction {
    if matches!(rule, SplitRule::Off) {
        return PassAction::Nothing;
    }
    if view.speaking {
        return if pass.is_some() {
            PassAction::StopAndRestart
        } else {
            PassAction::Nothing
        };
    }
    if !view.has_voice || view.rate <= 0 {
        return PassAction::Nothing;
    }
    if let Some(pass) = pass {
        // Covers everything said: use it or keep it, whatever the length of the note.
        if pass.heard_up_to == view.last_voice_end {
            return if pass.finished {
                PassAction::Take
            } else {
                PassAction::KeepRunning
            };
        }
        // A pass that cannot be started again yet: keep it rather than stop it, because
        // stopping buys nothing while the model is busy with another note.
        if model_busy && pass.running {
            return if pass.stoppable {
                PassAction::KeepRunning
            } else {
                PassAction::LetItFinish
            };
        }
        // A pass for an older pause, or one that heard more than was said: stale.
        return PassAction::StopAndRestart;
    }
    if model_busy {
        return PassAction::WaitForModel;
    }
    let heard_seconds = seconds(
        view.detected_up_to.saturating_sub(view.note_start),
        view.rate,
    );
    if heard_seconds < MIN_EARLY_SECONDS || heard_seconds > limits.max_seconds {
        return PassAction::Nothing;
    }
    if limits.audio_seconds_per_wall_second <= 0.0 {
        return PassAction::Nothing;
    }
    let predicted_ms = heard_seconds / limits.audio_seconds_per_wall_second * 1000.0;
    if predicted_ms > f64::from(limits.wait_budget_ms) {
        return PassAction::Nothing;
    }
    PassAction::StartEarly
}

/// Whether the detector is more than one tick behind the recorder.
fn detector_behind(view: SplitView) -> bool {
    let lag = view.recorded_up_to.saturating_sub(view.detected_up_to);
    seconds(lag, view.rate) > TICK_SECONDS
}

/// The silence length a rule is asking for, with a custom length winning.
fn silence_seconds(rule: SplitRule, custom_seconds: f64) -> f64 {
    let rule_seconds = match rule {
        SplitRule::Silence { seconds } => seconds,
        SplitRule::EveryOrSilence { seconds, .. } => seconds,
        SplitRule::Off | SplitRule::Every { .. } => 0.0,
    };
    if custom_seconds > 0.0 {
        custom_seconds
    } else {
        rule_seconds
    }
}

/// How long since someone last spoke, in seconds. Negative positions (which cannot happen)
/// read as no pause at all rather than a huge one.
fn pause_seconds_after_voice(view: SplitView) -> f64 {
    seconds(
        view.detected_up_to.saturating_sub(view.last_voice_end),
        view.rate,
    )
    .max(0.0)
}

/// The every-N rule: at the first pause of `pause_seconds` after the interval, or
/// regardless once `grace_seconds` have passed over it.
fn every_fires(
    minutes: f64,
    since_note: f64,
    pause: f64,
    speaking: bool,
    pause_seconds: f64,
    grace_seconds: f64,
) -> bool {
    if minutes <= 0.0 {
        return false;
    }
    let interval = minutes * 60.0;
    if speaking {
        return since_note >= interval + grace_seconds;
    }
    since_note >= interval && pause >= pause_seconds
}

/// How long until the every-N rule fires.
fn every_seconds_left(
    minutes: f64,
    since_note: f64,
    pause: f64,
    speaking: bool,
    pause_seconds: f64,
    grace_seconds: f64,
) -> f64 {
    if minutes <= 0.0 {
        return f64::INFINITY;
    }
    let interval = minutes * 60.0;
    let until_grace = (interval + grace_seconds - since_note).max(0.0);
    if speaking {
        return until_grace;
    }
    let until_interval = (interval - since_note).max(0.0);
    let until_pause = (pause_seconds - pause).max(0.0);
    until_interval.max(until_pause).min(until_grace)
}

/// `samples` at `rate` as seconds, 0 when the rate is not usable.
fn seconds(samples: i64, rate: i32) -> f64 {
    if rate <= 0 {
        0.0
    } else {
        samples as f64 / f64::from(rate)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Positions come from a device over FFI: nothing here may panic, whatever the view.
    #[test]
    fn extreme_positions_do_not_panic() {
        let view = SplitView {
            note_start: i64::MIN,
            detected_up_to: i64::MAX,
            recorded_up_to: i64::MAX,
            last_voice_end: i64::MIN,
            has_voice: true,
            speaking: false,
            rate: i32::MIN,
        };
        assert!(!should_split(
            view,
            SplitRule::Silence { seconds: 3.0 },
            0.7,
            60.0,
            0.0
        ));
        assert_eq!(
            seconds_until_split(view, SplitRule::Silence { seconds: 3.0 }, 0.7, 60.0, 0.0),
            None
        );
        assert_eq!(
            plan_pass(
                view,
                None,
                PassLimits {
                    max_seconds: 20.0,
                    wait_budget_ms: 10_000,
                    audio_seconds_per_wall_second: 1.0,
                },
                false,
                SplitRule::Silence { seconds: 3.0 },
            ),
            PassAction::Nothing
        );
        assert_eq!(behind_seconds(i64::MIN, Some(i64::MAX), 1, 20), 0);
        assert_eq!(
            settled_up_to(i64::MIN, i64::MAX, true, i32::MAX),
            i64::MAX - 2 * i64::from(i32::MAX)
        );
    }

    /// The one guard that stops PR #136 happening again in a new app.
    #[test]
    fn a_detector_behind_the_recorder_never_splits() {
        let view = SplitView {
            note_start: 0,
            detected_up_to: 94_000,
            recorded_up_to: 100_000,
            last_voice_end: 80_000,
            has_voice: true,
            speaking: false,
            rate: 1000,
        };
        assert!(!should_split(
            view,
            SplitRule::Silence { seconds: 3.0 },
            0.7,
            60.0,
            0.0
        ));
        // The same view judged from what was recorded would split: 20 s of silence.
        assert!(should_split(
            SplitView {
                recorded_up_to: 100_000,
                detected_up_to: 100_000,
                ..view
            },
            SplitRule::Silence { seconds: 3.0 },
            0.7,
            60.0,
            0.0
        ));
    }
}
