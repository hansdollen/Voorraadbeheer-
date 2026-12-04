"""Self-test of risk_lane.py with known cases. Run: python3 -m pytest scripts/test_risk_lane.py"""
import json, subprocess, sys, pathlib
import pytest
from risk_lane import load_rules, decide, main

RULES = load_rules("""
zwaar: migrations/**
zwaar: app/auth/**
zwaar: app/**/payment*.py
volledig: pyproject.toml
volledig: app/core/**
licht: docs/**
licht: **/*.md
""")

@pytest.mark.parametrize("files,lane,full", [
    (["docs/guide.md"], "licht", False),
    (["README.md", "app/x/notes.md"], "licht", False),
    (["app/appointments/service.py"], "normaal", False),
    (["docs/a.md", "app/appointments/service.py"], "normaal", False),
    (["migrations/0007_fee.sql"], "zwaar", True),
    (["app/auth/roles.py"], "zwaar", True),
    (["app/billing/sub/payment_fee.py"], "zwaar", True),
    (["app/billing/paymentx/fee.py"], "normaal", False),   # * stays inside one folder name part
    (["pyproject.toml"], "normaal", True),
    (["app/core/clock.py"], "normaal", True),
    (["docs/a.md", "migrations/1.sql"], "zwaar", True),     # highest lane wins
    (["app\\auth\\roles.py"], "zwaar", True),              # windows paths
    (["./migrations/1.sql"], "zwaar", True),
    ([".github/workflows/ci.yml"], "normaal", False),
])
def test_lane(files, lane, full):
    r = decide(files, RULES)
    assert (r["lane"], r["full_suite"]) == (lane, full), r

def test_auth_lookalike_not_zwaar():
    assert decide(["app/authentic/x.py"], RULES)["lane"] == "normaal"

@pytest.mark.parametrize("bad", ["zwar: x", "zwaar x", "zwaar:   "])
def test_invalid_rule_rejected(bad):
    with pytest.raises(ValueError):
        load_rules(bad)

def test_missing_risk_file_fails_safe(tmp_path, capsys):
    assert main(["--risk", str(tmp_path / "none.txt"), "a.py"]) == 2
    assert json.loads(capsys.readouterr().out)["lane"] == "zwaar"

def test_no_files_fails_safe(tmp_path, capsys, monkeypatch):
    f = tmp_path / "r.txt"; f.write_text("licht: docs/**\n")
    monkeypatch.setattr(sys, "stdin", __import__("io").StringIO(""))
    assert main(["--risk", str(f)]) == 2


def _repo(tmp_path):
    import subprocess as sp
    sp.run(["git", "init", "-q"], cwd=tmp_path, check=True)
    sp.run(["git", "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-q", "--allow-empty", "-m", "i"], cwd=tmp_path, check=True)
    (tmp_path / "r.txt").write_text("zwaar: migrations/**\n")
    return tmp_path


def test_git_counts_untracked_files(tmp_path, monkeypatch, capsys):
    r = _repo(tmp_path)
    (r / "migrations").mkdir()
    (r / "migrations" / "001.sql").write_text("x")
    monkeypatch.chdir(r)
    assert main(["--risk", "r.txt", "--git", "HEAD"]) == 0
    assert json.loads(capsys.readouterr().out)["lane"] == "zwaar"


def test_bad_git_ref_fails_safe(tmp_path, monkeypatch, capsys):
    monkeypatch.chdir(_repo(tmp_path))
    assert main(["--risk", "r.txt", "--git", "bestaatniet"]) == 2
    assert json.loads(capsys.readouterr().out)["lane"] == "zwaar"
