#!/usr/bin/env python3
"""Stop hook of the SDD pipeline. Blocks a stop once, and only when the trace contradicts itself.

- stdin: the hook input JSON. `stop_hook_active: true` means this hook already blocked once: let Claude stop.
- No `tools/trace_check.py` or `spec/trace.yaml` in the project: not an SDD repo, let Claude stop.
- Runs `trace_check.py --check` and reads its `FOUTEN n` line. Gaps and a stale document do not block
  (they are normal during a build); errors do: exit 2, the errors go to stderr as the reason.
- Never writes a file.
"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path


def main() -> int:
    try:
        data = json.loads(sys.stdin.read() or "{}")
    except ValueError:
        data = {}
    if data.get("stop_hook_active"):
        return 0
    root = Path(os.environ.get("CLAUDE_PROJECT_DIR") or data.get("cwd") or ".")
    tool, trace = root / "tools" / "trace_check.py", root / "spec" / "trace.yaml"
    if not (tool.exists() and trace.exists()):
        return 0
    try:
        r = subprocess.run([sys.executable, str(tool), "--check"], cwd=root, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return 0  # a gate that cannot run must not trap Claude; the CI gate still runs
    m = re.search(r"^FOUTEN (\d+)", r.stdout, re.M)
    if m and int(m.group(1)) > 0:
        fouten = [l.strip() for l in r.stdout.splitlines() if l.strip().startswith("FOUT ")]
        sys.stderr.write("De trace spreekt zichzelf tegen; herstel dit of meld het als afwijking voordat je stopt:\n" + "\n".join(fouten[:10]) + "\n")
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
