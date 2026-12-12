"""The fixtures, through the generated Python binding."""
import json
import sys

sys.path.insert(0, sys.argv[1])
import voicepad_core

cases = json.load(open(sys.argv[2], encoding="utf-8"))
for c in cases:
    got = voicepad_core.clean_transcript(c["text"], c["seconds"])
    assert got == c["expected"], (c["name"], got, c["expected"])
print(f"python: {len(cases)} cases agree")
