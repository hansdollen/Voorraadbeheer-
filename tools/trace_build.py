#!/usr/bin/env python3
# implements: [T2] — genereert spec/trace.yaml uit het P0-plan (F/T/AC/N), JUnit-XML en docs/sdd/trace-extra.yaml.
# Nooit met de hand bewerken: de trace is een afgeleide (trace.md). Gebruik: tools/trace_build.py <junit-dir> [--date YYYY-MM-DD]
import argparse, glob, hashlib, os, re, sys, xml.etree.ElementTree as ET
import yaml

AC_RE = re.compile(r"\bAC(\d+)\b")
ID_RE = re.compile(r"^(E\d+|DR\d+|AS\d+|TH\d+|A\d+|W\d+|status_map|trap)\b")


def sha16(path):
    return hashlib.sha256(open(path, "rb").read()).hexdigest()[:16] if os.path.exists(path) else None


def test_file(classname, root):
    if classname.endswith(".spec.ts"):  # vitest-junit (frontend): classname is het pad binnen frontend/; Playwright-junit (T24): alleen de bestandsnaam in frontend/e2e/
        path = "frontend/" + classname
        if not os.path.exists(os.path.join(root, path)) and os.path.exists(os.path.join(root, "frontend/e2e", classname)):
            return "frontend/e2e/" + classname
        return path
    if classname.startswith("scripts."):  # shell-tests (T25): classname scripts.smoke -> scripts/smoke.sh
        return "scripts/" + classname.split(".", 1)[1] + ".sh"
    parts = classname.split(".")
    base = os.path.join(root, "backend/src/test/kotlin", *parts[:-1], parts[-1].split("$")[0] + ".kt")
    return os.path.relpath(base, root)


IMPL_RE = re.compile(r"implements:\s*\[([^\]]+)\]")
def implements_reason(path, root):
    """Frontend-specs zonder AC: reden uit de 'implements:'-kop van het testbestand (schermen S*, A*, TH*, ux.*)."""
    full = os.path.join(root, path)
    if not path.startswith("frontend/") or not os.path.exists(full):
        return None
    m = IMPL_RE.search(open(full, encoding="utf-8").readline())
    return f"spec-element ({m.group(1).strip()})" if m else None
def load_junit(junit_dir, root):
    tests = []
    for x in sorted(glob.glob(os.path.join(junit_dir, "*.xml"))):
        for tc in ET.parse(x).getroot().iter("testcase"):  # nosemgrep: python.lang.security.use-defused-xml-parse.use-defused-xml-parse -- invoer is JUnit-XML uit onze eigen testruns, geen onbetrouwbare bron (DV34)
            name = tc.get("name") or ""
            failed = tc.find("failure") is not None or tc.find("error") is not None
            skipped = tc.find("skipped") is not None
            tests.append({
                "name": name,
                "file": test_file(tc.get("classname"), root),
                "result": "skipped" if skipped else ("fail" if failed else "pass"),
                "covers": sorted({f"AC{n}" for n in AC_RE.findall(name)}, key=lambda a: int(a[2:])),
            })
    return tests


def build(plan, extra, tests, date):
    red = extra.get("red_run") or {}
    accepted = extra.get("accepted_changes") or {}
    broken = extra.get("broken_impl") or []
    broken_names = set()
    for b in broken:
        src = b.get("source")
        if src and os.path.exists(src):
            for item in yaml.safe_load(open(src)) or []:
                broken_names.update(item.get("tests", []))
        broken_names.update(b.get("red", []))

    out_tests = {}
    for i, t in enumerate(tests, 1):
        rr = red.get(t["file"])
        proof = "broken-impl" if any(t["name"].startswith(n.rstrip(".")[:55]) or n.startswith(t["name"][:55]) for n in broken_names) else "n/a"
        entry = {
            "covers": t["covers"],
            "where": f"{t['file']}::{t['name']}",
            "level": "e2e" if t["file"].startswith("frontend/e2e/") else ("unit" if t["file"].startswith("frontend/") else "integration"),
            "last_run": {"result": t["result"], "date": date},
            "proof": proof,
        }
        if rr:
            now = sha16(t["file"])
            acc = accepted.get(t["file"])
            entry["red_run"] = {"date": str(rr.get("date")), "hash": rr.get("hash"), "hash_now": now}
            if acc and acc.get("hash") == now:  # gewijzigd na red_run, met deviation
                entry["red_run"].update({"hash": now, "changed_by": acc.get("deviation")})
        if not t["covers"]:
            m = ID_RE.match(t["name"])
            entry["no_ac_reason"] = f"constraint/architectuur ({m.group(1)})" if m else implements_reason(t["file"], ".")
        out_tests[f"TEST{i}"] = entry

    acceptance = {}
    for ac, a in (plan.get("acceptance") or {}).items():
        cov = [t for t in out_tests.values() if ac in t["covers"]]
        if not cov:
            status = "pending"
        elif any(t["last_run"]["result"] == "fail" for t in cov):
            status = "fail"
        elif all(t["last_run"]["result"] == "pass" for t in cov):
            status = "pass"
        else:
            status = "unverified"
        acceptance[ac] = {**a, "status": status}
    tasks = {}
    deferred = extra.get("deferred") or {}
    for tid, t in (plan.get("tasks") or {}).items():
        acs = [a for a, v in acceptance.items() if v["of"] == tid]
        done = bool(acs) and all(acceptance[a]["status"] == "pass" for a in acs)
        tasks[tid] = {**t, "status": "done" if done else ("doing" if any(acceptance[a]["status"] == "pass" for a in acs) else t.get("status", "todo"))}
    features = {}
    for fid, f in (plan.get("features") or {}).items():
        features[fid] = {**f, **({"deferred": deferred[fid]} if fid in deferred else {})}
    return {
        "generated": {"by": "tools/trace_build.py", "date": date, "note": "niet met de hand bewerken"},
        "features": features,
        "tasks": tasks,
        "acceptance": acceptance,
        "acceptance_nfr": plan.get("acceptance_nfr") or {},
        "tests": out_tests,
    }


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("junit_dir")
    ap.add_argument("--root", default=".")
    ap.add_argument("--date", required=True)
    ap.add_argument("--out", default="spec/trace.yaml")
    a = ap.parse_args(argv)
    plan = yaml.safe_load(open(os.path.join(a.root, "docs/sdd/P0-plan.yaml")))
    extra_path = os.path.join(a.root, "docs/sdd/trace-extra.yaml")
    extra = yaml.safe_load(open(extra_path)) if os.path.exists(extra_path) else {}
    trace = build(plan, extra or {}, load_junit(a.junit_dir, a.root), a.date)
    with open(os.path.join(a.root, a.out), "w") as fh:
        fh.write("# GEGENEREERD door tools/trace_build.py — niet met de hand bewerken (Claude Code weigert Edit)\n")
        yaml.safe_dump(trace, fh, allow_unicode=True, sort_keys=False, width=200)
    print(f"trace: {len(trace['tests'])} tests, {sum(1 for v in trace['acceptance'].values() if v['status']=='pass')}/{len(trace['acceptance'])} AC pass")


if __name__ == "__main__":
    sys.exit(main())
