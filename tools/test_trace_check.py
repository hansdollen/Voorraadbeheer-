#!/usr/bin/env python3
# implements: [T2, AC61] — self-test: elk ingebouwd defect moet gemeld worden (anders is de gate blind)
import copy, os, sys
sys.path.insert(0, os.path.dirname(__file__))
from trace_check import check

GOOD = {
    "features": {"F1": {"title": "x", "batch": "B1"}},
    "tasks": {"T1": {"feature": "F1", "status": "done"}},
    "acceptance": {"AC1": {"of": "T1", "risk": "high", "technique": "boundary", "status": "pass"}},
    "tests": {"TEST1": {"covers": ["AC1"], "where": "a::b", "last_run": {"result": "pass"}, "proof": "broken-impl",
                         "red_run": {"date": "2026-12-04", "hash": "h", "hash_now": "h"}}},
}

DEFECTS = {
    "feature zonder taak": lambda t: t["features"].update({"F2": {"title": "y", "batch": "B1"}}),
    "taak zonder AC": lambda t: t["tasks"].update({"T2": {"feature": "F1", "status": "todo"}}),
    "AC zonder test": lambda t: t["acceptance"].update({"AC2": {"of": "T1", "risk": "low", "technique": "scenario", "status": "pending"}}),
    "T done met AC niet pass": lambda t: t["acceptance"]["AC1"].update({"status": "fail"}),
    "AC pass met gefaalde test": lambda t: t["tests"]["TEST1"]["last_run"].update({"result": "fail"}),
    "test zonder covers en reden": lambda t: t["tests"].update({"TEST2": {"covers": [], "where": "c::d", "last_run": {"result": "pass"}}}),
    "high zonder bewijs": lambda t: t["tests"]["TEST1"].update({"proof": "n/a"}),
    "techniek past niet bij risk": lambda t: t["acceptance"]["AC1"].update({"technique": "scenario"}),
    "geen risk": lambda t: t["acceptance"]["AC1"].pop("risk"),
    "test zonder red_run": lambda t: t["tests"]["TEST1"].pop("red_run"),
    "test gewijzigd na red_run": lambda t: t["tests"]["TEST1"]["red_run"].update({"hash_now": "x"}),
    "AC naar onbekende taak": lambda t: t["acceptance"].update({"AC3": {"of": "T9", "risk": "low", "technique": "scenario"}}),
}


def main():
    e, g = check(GOOD, "G1 2026-12-04")
    assert not e and not g, f"schone trace gaf meldingen: {e} {g}"
    e, _ = check(GOOD, "draft")
    assert e, "spec zonder G1 niet gemeld"
    caught = 0
    for name, mutate in DEFECTS.items():
        t = copy.deepcopy(GOOD)
        mutate(t)
        e, g = check(t, "G1 2026-12-04")
        ok = bool(e or g)
        caught += ok
        print(("GEVANGEN " if ok else "GEMIST   ") + name)
    print(f"{caught}/{len(DEFECTS)} defecten gevangen (+ schone trace stil, spec-status gemeld)")
    return 0 if caught == len(DEFECTS) else 1


if __name__ == "__main__":
    sys.exit(main())
