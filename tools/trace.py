#!/usr/bin/env python3
# implements: [T2] — build-rules 2: elk getrackt bestand begint met een implements-header (of staat in het P0-plan als
# niet-commentaarbaar/gegenereerd), en elk spec-ID landt ergens (header of P0-plan spec_id_coverage). Exit 1 bij gaten.
import re, subprocess, sys
import yaml

NO_HEADER = re.compile(r"(^spec/spec\.yaml$|^docs/sdd/|^\.claude/hooks/|^tools/(test_)?risk_lane\.py$|__pycache__|\.json$|\.jar$|\.properties$|\.bundle$|\.lock$|^gradlew(\.bat)?$|\.gitignore$|^docs/sdd/runs/|^docs/traceability\.md$|\.png$|\.md$|\.pdf$|\.jpe?g$)")
ID = re.compile(r"\b(E\d+|A\d+|J\d|W\d+|DR\d+|S\d|TH\d+|N\d|X\d|P1|P2|P_sys|R1|R2)\b")


def spec_ids(spec):
    ids = set()
    f = spec["functional"]
    ids |= set(f["entities"]) | set(f["api"]) | set(f["workflows"]) | set(f["domain_rules"])
    ids |= {x["id"] for x in f["error_scenarios"]}
    ids |= set(spec["ux"]["screens"]) | {k for k in spec["nfr"] if re.fullmatch(r"N\d+", k)}
    ids |= {t["id"] for t in spec["security"]["threats"]} | set(spec["personas"]) | set(spec["security"]["rbac"]) - {"matrix_A_x_P"}
    return ids


def main():
    files = subprocess.run(["git", "ls-files"], capture_output=True, text=True, check=True).stdout.split()
    missing, seen = [], set()
    for f in files:
        if NO_HEADER.search(f):
            continue
        head = open(f, encoding="utf-8", errors="replace").read(600)
        m = re.search(r"implements:\s*\[?([^\]\n]*)", head)
        if not m:
            missing.append(f)
        else:
            seen |= set(ID.findall(m.group(1)))
    spec = yaml.safe_load(open("spec/spec.yaml"))
    plan = yaml.safe_load(open("docs/sdd/P0-plan.yaml"))
    planned = set()
    for group in (plan.get("spec_id_coverage") or {}).values():
        planned |= set(group)
    ids = spec_ids(spec)
    orphans = sorted(ids - seen - planned)
    not_built = sorted(ids - seen)
    print(f"bestanden zonder header: {len(missing)}")
    for f in missing:
        print("  ", f)
    print(f"spec-IDs: {len(ids)}, in code-headers: {len(ids & seen)}, alleen gepland: {len(not_built) - len(orphans)}, wees: {orphans}")
    return 1 if missing or orphans else 0


if __name__ == "__main__":
    sys.exit(main())
