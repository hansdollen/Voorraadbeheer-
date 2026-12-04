#!/usr/bin/env python3
"""Decide the SDD lane (licht/normaal/zwaar) from changed files and spec/risk-paths.txt.

risk-paths.txt, one rule per line:  <tag>: <glob>
  tags: zwaar | volledig | licht      ('**' = any depth, '*' = within one folder)
Changed files: arguments, stdin (one per line), or --git <base> (git diff --name-only plus untracked files).
Output: JSON {lane, full_suite, reasons}. The model may raise the lane, never lower it.
Exit 2 on a missing/invalid risk file or no changed files (fail safe: lane zwaar).
"""
import json, re, subprocess, sys

TAGS = ("zwaar", "volledig", "licht")
RANK = {"licht": 0, "normaal": 1, "zwaar": 2}


def glob_re(pattern):
    out, i = "", 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out += "(?:.*/)?"; i += 3
        elif pattern.startswith("**", i):
            out += ".*"; i += 2
        elif pattern[i] == "*":
            out += "[^/]*"; i += 1
        elif pattern[i] == "?":
            out += "[^/]"; i += 1
        else:
            out += re.escape(pattern[i]); i += 1
    return re.compile(out + r"\Z")


def load_rules(text):
    rules = {t: [] for t in TAGS}
    for n, line in enumerate(text.splitlines(), 1):
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        tag, sep, pat = line.partition(":")
        tag, pat = tag.strip(), pat.strip()
        if not sep or tag not in TAGS or not pat:
            raise ValueError(f"line {n}: expected '<zwaar|volledig|licht>: <glob>'")
        rules[tag].append((pat, glob_re(pat)))
    return rules


def decide(files, rules):
    lane, full, reasons = "licht", False, []
    for f in files:
        f = f.strip().replace("\\", "/")
        if f.startswith("./"):
            f = f[2:]
        if not f:
            continue
        hit = lambda tag: next((p for p, r in rules[tag] if r.match(f)), None)
        if (p := hit("zwaar")):
            this = "zwaar"; reasons.append(f"{f}: zwaar ({p})")
        elif (p := hit("licht")):
            this = "licht"
        else:
            this = "normaal"; reasons.append(f"{f}: normaal (no rule)")
        if (p := hit("volledig")):
            full = True; reasons.append(f"{f}: full suite ({p})")
        if RANK[this] > RANK[lane]:
            lane = this
    return {"lane": lane, "full_suite": full or lane == "zwaar", "reasons": reasons}


def main(argv):
    risk_file, files = "spec/risk-paths.txt", []
    args = list(argv)
    if "--risk" in args:
        i = args.index("--risk"); risk_file = args[i + 1]; del args[i:i + 2]
    if "--git" in args:
        i = args.index("--git"); base = args[i + 1]; del args[i:i + 2]
        try:
            files = subprocess.run(["git", "diff", "--name-only", base], capture_output=True,
                                   text=True, check=True).stdout.splitlines()
            files += subprocess.run(["git", "ls-files", "--others", "--exclude-standard"], capture_output=True,
                                    text=True, check=True).stdout.splitlines()  # new, untracked files count too
        except (subprocess.CalledProcessError, OSError) as e:
            print(json.dumps({"lane": "zwaar", "full_suite": True, "reasons": [f"error: git failed ({e})"]}))
            return 2
    files += args
    if not files and not sys.stdin.isatty():
        files = sys.stdin.read().splitlines()
    files = [f for f in files if f.strip()]
    try:
        rules = load_rules(open(risk_file, encoding="utf-8").read())
        if not files:
            raise ValueError("no changed files given")
    except (OSError, ValueError) as e:
        print(json.dumps({"lane": "zwaar", "full_suite": True, "reasons": [f"error: {e}"]}))
        return 2
    print(json.dumps(decide(files, rules), ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
