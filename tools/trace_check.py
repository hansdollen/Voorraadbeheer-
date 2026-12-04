#!/usr/bin/env python3
# implements: [T2, AC61] — trace-gate (trace.md "Gates"); rendert docs/traceability.md.
# Exit 1 bij fouten (de trace spreekt zichzelf tegen); met --strict ook bij gaten. Gebruik: tools/trace_check.py [--strict] [--batch B1]
import argparse, os, sys
import yaml

ALLOWED = {"high": {"boundary", "decision-table", "state-transition"},
           "mid": {"boundary", "decision-table", "state-transition", "equivalence", "data-combination"},
           "low": None}


def check(trace, spec_status=None, batch=None):
    errors, gaps = [], []
    F, T, AC, TESTS = trace.get("features", {}), trace.get("tasks", {}), trace.get("acceptance", {}), trace.get("tests", {})
    in_batch = lambda f: batch is None or F.get(f, {}).get("batch", "B1") == batch
    if spec_status is not None and not str(spec_status).startswith("G1 "):
        errors.append(f"spec meta.status is '{spec_status}', verwacht 'G1 <datum>'")
    for fid, f in F.items():
        if in_batch(fid) and not f.get("deferred") and not any(t.get("feature") == fid for t in T.values()):
            gaps.append(("keten", f"{fid} heeft geen taak"))
    for tid, t in T.items():
        if t.get("feature") not in F:
            errors.append(f"{tid} verwijst naar onbekende feature {t.get('feature')}")
            continue
        if not in_batch(t["feature"]) or t.get("batch") not in (None, batch or t.get("batch")):
            continue
        acs = [a for a, v in AC.items() if v.get("of") == tid]
        if not acs and t.get("batch") is None:
            gaps.append(("keten", f"{tid} heeft geen AC"))
        if t.get("status") == "done" and any(AC[a].get("status") != "pass" for a in acs):
            errors.append(f"{tid} is done terwijl een AC niet pass is")
    for aid, a in AC.items():
        if a.get("of") not in T:
            errors.append(f"{aid} verwijst naar onbekende taak {a.get('of')}")
        risk, tech = a.get("risk"), a.get("technique")
        if risk not in ALLOWED:
            gaps.append(("risico", f"{aid} zonder geldige risk"))
        elif ALLOWED[risk] is not None and tech not in ALLOWED[risk]:
            gaps.append(("techniek", f"{aid}: techniek '{tech}' niet toegestaan bij risk {risk}"))
        cov = [t for t in TESTS.values() if aid in t.get("covers", [])]
        if not cov and in_batch(T.get(a.get("of"), {}).get("feature")):
            gaps.append(("test", f"{aid} heeft geen test"))
        if a.get("status") == "pass":
            if not cov or any(t.get("last_run", {}).get("result") != "pass" for t in cov):
                errors.append(f"{aid} pass zonder geslaagde echte run van al zijn tests")
            if risk == "high" and not any(t.get("proof") in ("killed-mutant", "broken-impl") for t in cov):
                gaps.append(("proof", f"{aid} (high) zonder niet-zwak bewijs"))
    for tid, t in TESTS.items():
        if not t.get("covers") and not t.get("no_ac_reason"):
            gaps.append(("test", f"{tid} ({t.get('where','?')[:60]}) zonder covers en zonder reden"))
        rr = t.get("red_run")
        if rr is None and t.get("covers"):
            gaps.append(("red_run", f"{tid} zonder red_run"))
        elif rr and rr.get("hash_now") and rr["hash_now"] != rr.get("hash"):
            gaps.append(("red_run", f"{tid}: testbestand gewijzigd na red_run (deviation nodig)"))
    return errors, gaps


def render(trace, errors, gaps):
    L = ["# Traceability (gegenereerd door tools/trace_check.py)", "",
         f"Fouten: {len(errors)} · gaten: {len(gaps)}", "", "| F | T | AC | risk | status | tests | proof |", "|---|---|---|---|---|---|---|"]
    T, AC, TESTS = trace["tasks"], trace["acceptance"], trace["tests"]
    for aid, a in AC.items():
        cov = [k for k, t in TESTS.items() if aid in t.get("covers", [])]
        proof = sorted({TESTS[k].get("proof") for k in cov}) if cov else []
        L.append(f"| {T.get(a['of'], {}).get('feature','?')} | {a['of']} | {aid} | {a.get('risk')} | {a.get('status')} | {len(cov)} | {','.join(proof)} |")
    L += ["", "## Fouten", *[f"- {e}" for e in errors], "", "## Gaten", *[f"- [{k}] {m}" for k, m in gaps]]
    return "\n".join(L) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--trace", default="spec/trace.yaml")
    ap.add_argument("--spec", default="spec/spec.yaml")
    ap.add_argument("--out", default="docs/traceability.md")
    ap.add_argument("--strict", action="store_true")
    ap.add_argument("--strict-on", default="")
    ap.add_argument("--batch")
    a = ap.parse_args(argv)
    trace = yaml.safe_load(open(a.trace))
    status = (yaml.safe_load(open(a.spec)).get("meta") or {}).get("status") if os.path.exists(a.spec) else None
    errors, gaps = check(trace, status, a.batch)
    open(a.out, "w").write(render(trace, errors, gaps))
    kinds = {}
    for k, _ in gaps:
        kinds[k] = kinds.get(k, 0) + 1
    print(f"fouten {len(errors)}, gaten {len(gaps)} {kinds}")
    for e in errors[:20]:
        print("FOUT", e)
    strict_kinds = set(filter(None, a.strict_on.split(",")))
    blocking = [g for g in gaps if a.strict or g[0] in strict_kinds]
    return 1 if errors or blocking else 0


if __name__ == "__main__":
    sys.exit(main())
