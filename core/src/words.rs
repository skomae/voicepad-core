//! The user's own words, spelled the way they spell them.
//!
//! None of the on-device models takes a vocabulary list — Whisper here has no prompt and
//! the Parakeet/SenseVoice models ship no BPE vocabulary for hotwords — so the dictionary
//! improves their output afterwards, and the corrected text is what gets translated and
//! saved.
//!
//! One rule for four existing designs (Android, Apple, Coder, splort, Linux):
//!
//! - An entry is a pair: **spoken** (what the model tends to hear) → **written** (what the
//!   user wants). A bare spelling entry is `spoken == written`, which is what VoicePad and
//!   Apple store today.
//! - A run of heard words is replaced when their letters and digits match the entry's
//!   spoken key ignoring case, over a window joined only by spaces or hyphens
//!   (`"chat gpt"`, `"Chat-GPT"` → `"ChatGPT"`; `"voice pad"` → `"VoicePad"`), longest
//!   phrase first.
//! - Otherwise a fuzzy match is allowed only for spoken keys of 7+ letters that start with
//!   the same character, with the same number of words, and one edit (two at 10+ letters):
//!   `"Kubernetis"` → `"Kubernetes"`, but `"Jordon"` is left alone. Shorter words are too
//!   easily confused with ordinary ones.
//! - An all-lower-case `written` only fixes spelling, never the case the model chose; a
//!   mixed-case one fixes the case too.
//! - A possessive `'s`/`’s` on the last heard word is kept.
//! - Applying the corrector twice changes nothing the second time.
//!
//! What stays native: where the list lives (prefs, file, JSON), the dictionary UI,
//! offering [`new_words`] suggestions after an edit, splort's chat-name bias (that needs
//! app state, not text in/out), and whether the corrector runs before or after translation
//! (today: before).

use std::collections::HashSet;

/// One dictionary entry: what the model hears, and what the user wants written.
///
/// A bare spelling entry (VoicePad's and Apple's model) is `spoken == written`.
#[derive(uniffi::Record, Debug, Clone)]
pub struct WordEntry {
    pub spoken: String,
    pub written: String,
}

/// `text` with the user's words spelled the way they asked for.
///
/// Returns `text` unchanged when there are no usable entries or no words in it.
#[uniffi::export]
pub fn correct_words(text: &str, entries: Vec<WordEntry>) -> String {
    let entries = Entries::new(entries);
    if entries.is_empty() || text.trim().is_empty() {
        return text.to_owned();
    }
    let tokens = tokens(text, false);
    if tokens.is_empty() {
        return text.to_owned();
    }
    let max_window = entries.max_words + 2;
    let mut out = String::with_capacity(text.len());
    let mut copied_up_to = 0usize;
    let mut i = 0usize;
    while i < tokens.len() {
        match entries.match_at(text, &tokens, i, max_window) {
            Some((count, replacement)) => {
                out.push_str(&text[copied_up_to..tokens[i].start]);
                out.push_str(&replacement);
                copied_up_to = tokens[i + count - 1].end;
                i += count;
            }
            None => i += 1,
        }
    }
    out.push_str(&text[copied_up_to..]);
    out
}

/// Words in `after` that were not in `before`, in the order they first appear, each once.
///
/// What a user typed after an edit is a candidate for the dictionary. Case matters
/// (`"iphone"` → `"iPhone"` is a new word), plain numbers do not count, and a possessive
/// `'s` is dropped so `"Kubernetes's"` offers `"Kubernetes"`. Anything already in `known`
/// (any dictionary, case-exact) is left out.
#[uniffi::export]
pub fn new_words(before: &str, after: &str, known: Vec<String>) -> Vec<String> {
    let old: HashSet<String> = words(before).into_iter().map(strip_possessive).collect();
    let skip: HashSet<String> = known.into_iter().collect();
    let mut seen: HashSet<String> = HashSet::new();
    let mut out: Vec<String> = Vec::new();
    for word in words(after) {
        let word = strip_possessive(word);
        if old.contains(&word) || skip.contains(&word) || !word.chars().any(|c| c.is_alphabetic()) {
            continue;
        }
        if seen.insert(word.clone()) {
            out.push(word);
        }
    }
    out
}

/// The letters and digits of `text`, lower case: how an entry and heard text compare.
fn key(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars().filter(|c| c.is_alphanumeric()) {
        out.extend(c.to_lowercase());
    }
    out
}

/// `text` cleaned up for use as an entry: trimmed, inner whitespace collapsed; `None` when
/// it holds no letter or digit.
fn clean(text: &str) -> Option<String> {
    let collapsed = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.chars().any(|c| c.is_alphanumeric()) {
        Some(collapsed)
    } else {
        None
    }
}

/// A word of `text` as it stands, without surrounding punctuation.
struct Token {
    start: usize,
    end: usize,
}

/// Every word of `text`, as byte ranges.
///
/// `hyphens` keeps `-` inside a word, for the spelling side (`"Chat-GPT"` is one entry
/// word). The heard side stops at a hyphen so the window can join across it.
fn tokens(text: &str, hyphens: bool) -> Vec<Token> {
    let mut out = Vec::new();
    let mut start: Option<usize> = None;
    for (idx, c) in text.char_indices() {
        let inside = c.is_alphanumeric() || c == '\'' || c == '’' || (hyphens && c == '-');
        match start {
            None => {
                if c.is_alphanumeric() {
                    start = Some(idx);
                }
            }
            Some(begin) => {
                if !inside {
                    out.push(Token {
                        start: begin,
                        end: idx,
                    });
                    start = None;
                }
            }
        }
    }
    if let Some(begin) = start {
        out.push(Token {
            start: begin,
            end: text.len(),
        });
    }
    out
}

/// The words of `text` as written, without surrounding punctuation.
fn words(text: &str) -> Vec<String> {
    tokens(text, true)
        .into_iter()
        .map(|t| {
            text[t.start..t.end]
                .trim_end_matches(['\'', '’', '-'])
                .to_owned()
        })
        .filter(|w| !w.is_empty())
        .collect()
}

fn strip_possessive(word: String) -> String {
    for suffix in ["'s", "’s"] {
        if word.len() > suffix.len() && word.ends_with(suffix) {
            return word[..word.len() - suffix.len()].to_owned();
        }
    }
    word
}

fn split_possessive(word: &str) -> (&str, &str) {
    for suffix in ["'s", "’s"] {
        if word.len() > suffix.len() && word.ends_with(suffix) {
            let at = word.len() - suffix.len();
            return (&word[..at], &word[at..]);
        }
    }
    (word, "")
}

/// Levenshtein distance, giving up (returning `limit + 1`) once a row cannot be under it.
fn edit_distance(a: &str, b: &str, limit: usize) -> usize {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    if a.len().abs_diff(b.len()) > limit {
        return limit + 1;
    }
    let mut prev: Vec<usize> = (0..=b.len()).collect();
    let mut cur = vec![0usize; b.len() + 1];
    for i in 1..=a.len() {
        cur[0] = i;
        let mut row_min = cur[0];
        for j in 1..=b.len() {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            cur[j] = (prev[j] + 1).min(cur[j - 1] + 1).min(prev[j - 1] + cost);
            row_min = row_min.min(cur[j]);
        }
        if row_min > limit {
            return limit + 1;
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    prev[b.len()]
}

struct Entry {
    spoken_key: String,
    spoken_words: usize,
    written: String,
    /// The written form has a capital, so it may change the case the model chose.
    fixes_case: bool,
}

struct Entries {
    entries: Vec<Entry>,
    max_words: usize,
}

impl Entries {
    fn new(input: Vec<WordEntry>) -> Self {
        let mut seen: HashSet<(String, String)> = HashSet::new();
        let mut entries: Vec<Entry> = Vec::new();
        for WordEntry { spoken, written } in input {
            let (Some(spoken), Some(written)) = (clean(&spoken), clean(&written)) else {
                continue;
            };
            if !seen.insert((spoken.clone(), written.clone())) {
                continue;
            }
            let spoken_key = key(&spoken);
            if spoken_key.is_empty() {
                continue;
            }
            entries.push(Entry {
                spoken_key,
                spoken_words: words(&spoken).len().max(1),
                fixes_case: written.chars().any(|c| c.is_uppercase()),
                written,
            });
        }
        // Longer phrases first, so "Claude Code" wins over "Claude".
        entries.sort_by(|a, b| {
            b.spoken_words.cmp(&a.spoken_words).then(
                b.spoken_key
                    .chars()
                    .count()
                    .cmp(&a.spoken_key.chars().count()),
            )
        });
        let max_words = entries.iter().map(|e| e.spoken_words).max().unwrap_or(0);
        Self { entries, max_words }
    }

    fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// The number of tokens from `i` to replace and their replacement, or `None`.
    fn match_at(
        &self,
        text: &str,
        tokens: &[Token],
        i: usize,
        max_window: usize,
    ) -> Option<(usize, String)> {
        // Joining stops at anything but spaces or hyphens between words.
        let mut windows = 1usize;
        while windows < max_window && i + windows < tokens.len() {
            let gap = &text[tokens[i + windows - 1].end..tokens[i + windows].start];
            if gap.is_empty() || !gap.chars().all(|c| c == ' ' || c == '-') {
                break;
            }
            windows += 1;
        }
        for entry in &self.entries {
            for n in (1..=windows).rev() {
                let raw = &text[tokens[i].start..tokens[i + n - 1].end];
                let (heard, possessive) = split_possessive(raw);
                let heard_key = key(heard);
                let replacement = match (heard_key == entry.spoken_key, n == entry.spoken_words) {
                    (true, _) => {
                        if entry.fixes_case || n > 1 {
                            entry.written.clone()
                        } else {
                            heard.to_owned()
                        }
                    }
                    (false, true) if fuzzy(entry, &heard_key) => {
                        if entry.fixes_case {
                            entry.written.clone()
                        } else {
                            entry.written.to_lowercase()
                        }
                    }
                    _ => continue,
                };
                return Some((n, format!("{replacement}{possessive}")));
            }
        }
        None
    }
}

fn fuzzy(entry: &Entry, heard: &str) -> bool {
    let length = entry.spoken_key.chars().count();
    if length < 7 || heard.is_empty() || heard.chars().next() != entry.spoken_key.chars().next() {
        return false;
    }
    let limit = if length >= 10 { 2 } else { 1 };
    edit_distance(&entry.spoken_key, heard, limit) <= limit
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bare(words: &[&str]) -> Vec<WordEntry> {
        words
            .iter()
            .map(|w| WordEntry {
                spoken: (*w).to_owned(),
                written: (*w).to_owned(),
            })
            .collect()
    }

    #[test]
    fn a_bare_entry_fixes_spelling_and_phrases() {
        assert_eq!(
            correct_words("chat gpt is down", bare(&["ChatGPT"])),
            "ChatGPT is down"
        );
        assert_eq!(
            correct_words("voice pad rocks", bare(&["VoicePad"])),
            "VoicePad rocks"
        );
    }
}
