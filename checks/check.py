"""The fixtures, through the generated Python binding.

Usage: check.py <generated/python> <fixtures.json>...

Every case names its rule, so one run covers every rule and `checks/run.sh` can loop
over `fixtures/*.json`.
"""
import json
import sys

sys.path.insert(0, sys.argv[1])
import voicepad_core as vp  # noqa: E402


def camel(name):
    """KEPT_TOO_SHORT -> KeptTooShort: the name a fixture uses."""
    return "".join(part.capitalize() for part in name.split("_"))


def name_of(value):
    return None if value is None else camel(value.name)


def split_rule(c):
    kind = c["split_rule"]
    if kind == "Off":
        return vp.SplitRule.OFF()
    if kind == "Silence":
        return vp.SplitRule.SILENCE(seconds=c["seconds"])
    if kind == "Every":
        return vp.SplitRule.EVERY(minutes=c["minutes"])
    if kind == "EveryOrSilence":
        return vp.SplitRule.EVERY_OR_SILENCE(minutes=c["minutes"], seconds=c["seconds"])
    raise AssertionError(f"unknown split rule {kind}")


def view(c):
    v = c["view"]
    return vp.SplitView(
        note_start=v["note_start"],
        detected_up_to=v["detected_up_to"],
        recorded_up_to=v["recorded_up_to"],
        last_voice_end=v["last_voice_end"],
        has_voice=v["has_voice"],
        speaking=v["speaking"],
        rate=v["rate"],
    )


def pass_view(c):
    if not c["has_pass"]:
        return None
    return vp.PassView(
        heard_up_to=c["heard_up_to"],
        running=c["pass_running"],
        finished=c["pass_finished"],
        stoppable=c["pass_stoppable"],
        took_ms=c["took_ms"],
    )


def final_limits(c):
    limits = c.get("limits") or {
        "min_seconds": 2.0,
        "max_seconds": 20.0,
        "timeout_ms": 10000,
        "min_language_words": 4,
    }
    return vp.FinalLimits(
        min_seconds=limits["min_seconds"],
        max_seconds=limits["max_seconds"],
        timeout_ms=limits["timeout_ms"],
        min_language_words=limits["min_language_words"],
    )


def pass_limits(c):
    limits = c["limits"]
    return vp.PassLimits(
        max_seconds=limits["max_seconds"],
        wait_budget_ms=limits["wait_budget_ms"],
        audio_seconds_per_wall_second=limits["audio_seconds_per_wall_second"],
    )


def entries(c):
    return [
        vp.WordEntry(spoken=e["spoken"], written=e["written"]) for e in c["entries"]
    ]


def run(c):
    """(value, how to compare it) for one case."""
    rule = c["rule"]
    if rule == "clean_transcript":
        return vp.clean_transcript(c["text"], c["seconds"]), str
    if rule == "is_substantive":
        return vp.is_substantive(c["text"]), bool
    if rule == "is_only_fillers":
        return vp.is_only_fillers(c["text"]), bool
    if rule == "is_speech_segment":
        return vp.is_speech_segment(c["text"]), bool
    if rule == "fillers":
        return vp.fillers(), list
    if rule == "correct_words":
        once = vp.correct_words(c["text"], entries(c))
        twice = vp.correct_words(once, entries(c))
        assert twice == once, f"{c['name']}: not idempotent ({once!r} -> {twice!r})"
        return once, str
    if rule == "new_words":
        return vp.new_words(c["before"], c["after"], c["known"]), list
    if rule == "final_skip":
        return name_of(vp.final_skip(c["seconds"], c["live_words"], final_limits(c))), None
    if rule == "final_problem":
        return name_of(vp.final_problem(c["live_words"], c["final_words"])), None
    if rule == "final_lost_language":
        return (
            name_of(vp.final_lost_language(c["live"], c["final"], c["min_language_words"])),
            None,
        )
    if rule == "final_verdict":
        return (
            name_of(
                vp.final_verdict(
                    c["live"], c["final"], c["live_words"], c["final_words"], final_limits(c)
                )
            ),
            None,
        )
    if rule == "word_count":
        return vp.word_count(c["text"]), int
    if rule == "cjk_word_count":
        return vp.cjk_word_count(c["text"]), int
    if rule == "should_split":
        return (
            vp.should_split(
                view(c), split_rule(c), c["pause_seconds"], c["grace_seconds"], c["custom_seconds"]
            ),
            bool,
        )
    if rule == "seconds_until_split":
        return (
            vp.seconds_until_split(
                view(c), split_rule(c), c["pause_seconds"], c["grace_seconds"], c["custom_seconds"]
            ),
            "float",
        )
    if rule == "behind_seconds":
        return (
            vp.behind_seconds(
                c["recorded_up_to"], c["oldest_waiting_end"], c["rate"], c["notice_seconds"]
            ),
            int,
        )
    if rule == "oldest_waiting":
        return vp.oldest_waiting(c["in_flight_end"], c["pending_ends"]), int
    if rule == "settled_up_to":
        return (
            vp.settled_up_to(c["committed_up_to"], c["detected_up_to"], c["idle"], c["rate"]),
            int,
        )
    if rule == "room_level_db":
        return vp.room_level_db(c["block_levels_db"]), "float"
    if rule == "counts_as_talking":
        return (
            vp.counts_as_talking(c["has_voice"], c["seconds"], c["level_db"], c["room_db"]),
            bool,
        )
    if rule == "plan_pass":
        return (
            name_of(
                vp.plan_pass(
                    view(c), pass_view(c), pass_limits(c), c["model_busy"], split_rule(c)
                )
            ),
            None,
        )
    raise AssertionError(f"unknown rule {rule}")


def check(c):
    got, how = run(c)
    expected = c["expected"]
    if how == "float":
        ok = (got is None and expected is None) or (
            got is not None and expected is not None and abs(got - expected) < 1e-9
        )
    elif how == list:
        ok = [str(x) for x in got] == expected
    else:
        ok = got == expected
    assert ok, f"{c['name']}: {got!r} != {expected!r}"


total = 0
for path in sys.argv[2:]:
    cases = json.load(open(path, encoding="utf-8"))
    for c in cases:
        check(c)
    total += len(cases)
    print(f"python: {len(cases)} cases agree ({path.split('/')[-1]})")
print(f"python: {total} cases agree")
