# implements: [T2] — opzettelijke breuken (broken_impl, build-rules 13): breuk toepassen, gerichte tests draaien, rode tests noteren, herstellen
"""Gebruik: python3 tools/break_run.py <breuken.yaml> <uitvoer.yaml>

breuken.yaml:
  backend_tests: ["nl.voorraad.export.ExportCsvTest"]     # gradle --tests filters (backend)
  frontend: false                                         # true -> npx ng test --no-watch in frontend/
  breaks:
    - {break: "omschrijving", file: pad, find: "exacte tekst", replace: "nieuwe tekst"}

Elke breuk: 'find' moet precies één keer voorkomen (anders: anker-fout, niet geteld).
Een build zonder testresultaat telt als 'compileerfout' (niet als gevangen en niet als overleefd).
"""
import glob
import os
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def backend(filters):
    res_dir = os.path.join(ROOT, "backend/build/test-results/test")
    shutil.rmtree(res_dir, ignore_errors=True)
    cmd = ["./gradlew", "-q", ":backend:test"]
    for f in filters:
        cmd += ["--tests", f]
    p = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, timeout=1800)
    files = glob.glob(os.path.join(res_dir, "TEST-*.xml"))
    if not files:
        return None, (p.stdout + p.stderr)[-2000:]
    red = []
    for f in files:
        for tc in ET.parse(f).getroot().iter("testcase"):  # nosemgrep: python.lang.security.use-defused-xml-parse.use-defused-xml-parse -- invoer is JUnit-XML uit onze eigen testruns, geen onbetrouwbare bron (DV34)
            if tc.find("failure") is not None or tc.find("error") is not None:
                red.append(tc.get("name")[:55])
    return red, None


def frontend():
    env = dict(os.environ, NO_COLOR="1", FORCE_COLOR="0")
    p = subprocess.run(["npx", "ng", "test", "--no-watch"], cwd=os.path.join(ROOT, "frontend"), capture_output=True, text=True, timeout=900, env=env)
    out = re.sub(r"\x1b\[[0-9;]*m", "", p.stdout + p.stderr)
    if "Test Files" not in out:
        return None, out[-2000:]
    red = sorted(set(m.strip()[:80] for m in re.findall(r"(?m)^\s*(?:×|✗|FAIL)\s+(.+?)(?:\s+\d+ms)?$", out)))
    if p.returncode != 0 and not red:
        red = ["(rood, naam niet herkend)"]
    return red, None


def main():
    spec = yaml.safe_load(open(sys.argv[1]))
    # nulmeting: zonder breuk moet alles groen zijn, anders telt elke breuk ten onrechte als gevangen
    base, err = frontend() if spec.get("frontend") else backend(spec.get("backend_tests", []))
    if base is None or base:
        sys.exit(f"nulmeting niet groen ({'bouwfout' if base is None else len(base)} rood); eerst de suite herstellen")
    out = []
    for b in spec["breaks"]:
        path = os.path.join(ROOT, b["file"])
        original = open(path, encoding="utf-8").read()
        n = original.count(b["find"])
        if n != 1:
            out.append({"break": b["break"], "result": f"anker-fout ({n}x gevonden)"})
            print("ANKER", b["break"], n, flush=True)
            continue
        try:
            open(path, "w", encoding="utf-8").write(original.replace(b["find"], b["replace"]))
            red, err = frontend() if spec.get("frontend") else backend(spec.get("backend_tests", []))
        finally:
            open(path, "w", encoding="utf-8").write(original)
        if red is None:
            out.append({"break": b["break"], "result": "compileerfout (niet geteld)"})
        else:
            out.append({"break": b["break"], "red": len(red), "tests": red})
        print(out[-1]["break"], "->", out[-1].get("red", out[-1].get("result")), flush=True)
    caught = sum(1 for o in out if o.get("red", 0) > 0)
    survived = [o["break"] for o in out if o.get("red") == 0]
    with open(sys.argv[2], "w", encoding="utf-8") as fh:
        fh.write(f"# {spec.get('title', 'breuken')}: {caught} gevangen, {len(survived)} overleefd, {len(out) - caught - len(survived)} niet geteld\n")
        yaml.safe_dump(out, fh, allow_unicode=True, sort_keys=False, width=200)
    print("GEVANGEN", caught, "OVERLEEFD", survived)


if __name__ == "__main__":
    main()
