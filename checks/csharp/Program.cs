using System.Text.Json;
using uniffi.voicepad_core;

// The fixtures, through the generated C# binding. Every case names its rule, so one run
// covers every rule and run.sh loops over fixtures/*.json.
int total = 0, bad = 0;
foreach (var path in args)
{
    var cases = JsonDocument.Parse(File.ReadAllText(path)).RootElement;
    int count = 0, failed = 0;
    foreach (var c in cases.EnumerateArray())
    {
        count++;
        var problem = Check(c);
        if (problem is null) continue;
        failed++;
        bad++;
        Console.WriteLine($"C# differs: {Str(c, "name")}: {problem}");
    }
    total += count;
    Console.WriteLine($"C#: {count - failed} of {count} agree ({Path.GetFileName(path)})");
}
Console.WriteLine($"C#: {total - bad} of {total} agree");
return bad == 0 && total > 0 ? 0 : 1;

static string? Check(JsonElement c) => Str(c, "rule") switch
{
    "clean_transcript" => Text(c, VoicepadCoreMethods.CleanTranscript(Str(c, "text"), Num(c, "seconds"))),
    "is_substantive" => Flag(c, VoicepadCoreMethods.IsSubstantive(Str(c, "text"))),
    "is_only_fillers" => Flag(c, VoicepadCoreMethods.IsOnlyFillers(Str(c, "text"))),
    "is_speech_segment" => Flag(c, VoicepadCoreMethods.IsSpeechSegment(Str(c, "text"))),
    "fillers" => Texts(c, VoicepadCoreMethods.Fillers()),
    "correct_words" => Corrected(c),
    "new_words" => Texts(c, VoicepadCoreMethods.NewWords(Str(c, "before"), Str(c, "after"),
        c.GetProperty("known").EnumerateArray().Select(k => k.GetString()!).ToArray())),
    "final_skip" => Name(c, VoicepadCoreMethods.FinalSkip(
        Num(c, "seconds"), U32(c, "live_words"), FinalLimitsOf(c))?.ToString()),
    "final_problem" => Name(c, VoicepadCoreMethods.FinalProblem(
        U32(c, "live_words"), U32(c, "final_words"))?.ToString()),
    "final_lost_language" => Name(c, VoicepadCoreMethods.FinalLostLanguage(
        Str(c, "live"), Str(c, "final"), U32(c, "min_language_words"))?.ToString()),
    "final_verdict" => Name(c, VoicepadCoreMethods.FinalVerdict(
        Str(c, "live"), Str(c, "final"), U32(c, "live_words"), U32(c, "final_words"),
        FinalLimitsOf(c)).ToString()),
    "word_count" => Whole(c, (long)VoicepadCoreMethods.WordCount(Str(c, "text"))),
    "cjk_word_count" => Whole(c, (long)VoicepadCoreMethods.CjkWordCount(Str(c, "text"))),
    "should_split" => Flag(c, VoicepadCoreMethods.ShouldSplit(
        ViewOf(c), SplitRuleOf(c), Num(c, "pause_seconds"), Num(c, "grace_seconds"),
        Num(c, "custom_seconds"))),
    "seconds_until_split" => Seconds(c, VoicepadCoreMethods.SecondsUntilSplit(
        ViewOf(c), SplitRuleOf(c), Num(c, "pause_seconds"), Num(c, "grace_seconds"),
        Num(c, "custom_seconds"))),
    "behind_seconds" => Whole(c, VoicepadCoreMethods.BehindSeconds(
        I64(c, "recorded_up_to"), OptionalI64(c, "oldest_waiting_end"),
        (int)I64(c, "rate"), I64(c, "notice_seconds"))),
    "oldest_waiting" => WholeOptional(c, VoicepadCoreMethods.OldestWaiting(
        OptionalI64(c, "in_flight_end"),
        c.GetProperty("pending_ends").EnumerateArray().Select(p => p.GetInt64()).ToArray())),
    "settled_up_to" => Whole(c, VoicepadCoreMethods.SettledUpTo(
        I64(c, "committed_up_to"), I64(c, "detected_up_to"), Bool(c, "idle"), (int)I64(c, "rate"))),
    "room_level_db" => Seconds(c, VoicepadCoreMethods.RoomLevelDb(
        c.GetProperty("block_levels_db").EnumerateArray().Select(l => l.GetDouble()).ToArray())),
    "counts_as_talking" => Flag(c, VoicepadCoreMethods.CountsAsTalking(
        Bool(c, "has_voice"), Num(c, "seconds"), Num(c, "level_db"),
        c.GetProperty("room_db").ValueKind == JsonValueKind.Number ? Num(c, "room_db") : null)),
    "plan_pass" => Name(c, VoicepadCoreMethods.PlanPass(
        ViewOf(c), PassOf(c), PassLimitsOf(c), Bool(c, "model_busy"), SplitRuleOf(c)).ToString()),
    _ => "unknown rule",
};

// The rule is idempotent, so the fixture proves it.
static string? Corrected(JsonElement c)
{
    var entries = c.GetProperty("entries").EnumerateArray()
        .Select(e => new WordEntry(Str(e, "spoken"), Str(e, "written"))).ToArray();
    var once = VoicepadCoreMethods.CorrectWords(Str(c, "text"), entries);
    var twice = VoicepadCoreMethods.CorrectWords(once, entries);
    return string.Equals(once, twice, StringComparison.Ordinal)
        ? Text(c, once)
        : $"not idempotent ({once} -> {twice})";
}

static string Str(JsonElement c, string key) =>
    c.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString()! : "";

static double Num(JsonElement c, string key) =>
    c.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : 0;

static long I64(JsonElement c, string key) =>
    c.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetInt64() : 0;

static uint U32(JsonElement c, string key) => (uint)I64(c, key);

static bool Bool(JsonElement c, string key) =>
    c.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.True;

static long? OptionalI64(JsonElement c, string key) =>
    c.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetInt64() : null;

static string? Text(JsonElement c, string got) =>
    string.Equals(got, c.GetProperty("expected").GetString(), StringComparison.Ordinal) ? null : got;

static string? Texts(JsonElement c, string[] got)
{
    var expected = c.GetProperty("expected").EnumerateArray().Select(e => e.GetString()!).ToArray();
    return got.SequenceEqual(expected, StringComparer.Ordinal) ? null : string.Join(", ", got);
}

static string? Flag(JsonElement c, bool got) =>
    got == c.GetProperty("expected").GetBoolean() ? null : got.ToString();

static string? Whole(JsonElement c, long got) =>
    got == c.GetProperty("expected").GetInt64() ? null : got.ToString();

static string? WholeOptional(JsonElement c, long? got)
{
    var expected = c.GetProperty("expected");
    var ok = got is null
        ? expected.ValueKind == JsonValueKind.Null
        : expected.ValueKind == JsonValueKind.Number && got == expected.GetInt64();
    return ok ? null : got?.ToString() ?? "null";
}

static string? Seconds(JsonElement c, double? got)
{
    var expected = c.GetProperty("expected");
    var ok = got is null
        ? expected.ValueKind == JsonValueKind.Null
        : expected.ValueKind == JsonValueKind.Number && Math.Abs(got.Value - expected.GetDouble()) < 1e-9;
    return ok ? null : got?.ToString() ?? "null";
}

// An outcome or action: the fixture holds the Rust variant name, which is the C# name too.
static string? Name(JsonElement c, string? got)
{
    var expected = c.GetProperty("expected");
    var wanted = expected.ValueKind == JsonValueKind.String ? expected.GetString() : null;
    return string.Equals(got, wanted, StringComparison.Ordinal) ? null : got ?? "null";
}

static SplitView ViewOf(JsonElement c)
{
    var v = c.GetProperty("view");
    return new SplitView(I64(v, "note_start"), I64(v, "detected_up_to"), I64(v, "recorded_up_to"),
        I64(v, "last_voice_end"), Bool(v, "has_voice"), Bool(v, "speaking"), (int)I64(v, "rate"));
}

static PassView? PassOf(JsonElement c) => Bool(c, "has_pass")
    ? new PassView(I64(c, "heard_up_to"), Bool(c, "pass_running"), Bool(c, "pass_finished"),
        Bool(c, "pass_stoppable"), U32(c, "took_ms"))
    : null;

static SplitRule SplitRuleOf(JsonElement c) => Str(c, "split_rule") switch
{
    "Off" => new SplitRule.Off(),
    "Silence" => new SplitRule.Silence(Num(c, "seconds")),
    "Every" => new SplitRule.Every(Num(c, "minutes")),
    _ => new SplitRule.EveryOrSilence(Num(c, "minutes"), Num(c, "seconds")),
};

static FinalLimits FinalLimitsOf(JsonElement c)
{
    if (!c.TryGetProperty("limits", out var l) || l.ValueKind != JsonValueKind.Object)
        return new FinalLimits(2.0, 20.0, 10_000, 4);
    return new FinalLimits(Num(l, "min_seconds"), Num(l, "max_seconds"),
        U32(l, "timeout_ms"), U32(l, "min_language_words"));
}

static PassLimits PassLimitsOf(JsonElement c)
{
    var l = c.GetProperty("limits");
    return new PassLimits(Num(l, "max_seconds"), U32(l, "wait_budget_ms"),
        Num(l, "audio_seconds_per_wall_second"));
}
