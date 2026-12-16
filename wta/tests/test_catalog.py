"""MRC-26: the case catalog is one source, its generated files are current, and its seeding is total.

- `gen_catalog.py --check` passes (the Python enum, the Java enum and docs/wta-cases.md are current).
- The lint refuses an entry outside the catalog's vocabulary.
- Adding a case is one YAML entry: the new case reaches all three generated files.
- coverage.md has exactly one row for every finding in the seeding sources, every case it names
  exists, and it agrees with each case's `seeded_by` in both directions.
- Every git rough edge the slice lists seeds at least one case.
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

import pytest
import yaml

REPO = Path(__file__).resolve().parents[2]
TOOLS = REPO / "wta" / "tools"
sys.path.insert(0, str(TOOLS))

import gen_catalog  # noqa: E402

from wta.cases import CaseClass, Severity, WtaCase  # noqa: E402

EPIC = REPO / "results" / "epic-monorepo-cache"
SOURCES = [
    EPIC / "manual-acceptance" / "findings.yaml",
    EPIC / "manual-acceptance-2" / "findings.yaml",
    EPIC / "manual-acceptance-3" / "findings.yaml",
    EPIC / "attribution" / "attribution.yaml",
]
COVERAGE = REPO / "wta" / "catalog" / "coverage.md"
SLICE_GIT_EDGES = {
    "moved-worktree-dir", "deleted-worktree-dir", "prune", "locked", "relative-gitdir",
    "branch-checked-out-twice", "per-worktree-config", "sparse-checkout",
    "unreadable-ref", "corrupt-record", "interrupted-operation", "concurrent-writer",
}
# MRC-50: these edges seeded only cases MRC-49 retired (wta no longer judges work), so no live
# case lists them; coverage.md still holds a row for each, saying so.
RETIRED_GIT_EDGES = {
    "submodules", "untracked-operator-files", "ignored-operator-files", "reflog-only-commits", "stash",
}
ROW = re.compile(r"^\| `([^`]+)` \|(.*)\|\s*$")
NOT_A_CASE = "not a worktree case:"


@pytest.fixture(scope="module")
def catalog() -> gen_catalog.Catalog:
    return gen_catalog.load()


@pytest.fixture(scope="module")
def coverage() -> dict[str, list[str] | None]:
    """finding id or git:<edge> -> case ids, or None for 'not a worktree case'. Fails on a duplicate row."""
    rows: dict[str, list[str] | None] = {}
    for line in COVERAGE.read_text(encoding="utf-8").splitlines():
        m = ROW.match(line)
        if not m:
            continue
        key, rest = m.group(1), m.group(2)
        mapping = rest.rsplit("|", 1)[-1].strip()
        assert key not in rows, f"coverage.md: two rows for {key}"
        if mapping.startswith(NOT_A_CASE):
            assert mapping[len(NOT_A_CASE):].strip(), f"coverage.md: {key} gives no reason"
            rows[key] = None
        else:
            ids = re.findall(r"`(WTA-[A-Z0-9-]+)`", mapping)
            assert ids, f"coverage.md: {key} maps to neither a case nor 'not a worktree case: <reason>'"
            rows[key] = ids
    return rows


def test_generated_files_are_current():
    proc = subprocess.run(
        [sys.executable, str(TOOLS / "gen_catalog.py"), "--check"], capture_output=True, text=True
    )
    assert proc.returncode == 0, proc.stdout + proc.stderr


def test_python_enum_is_the_catalog(catalog):
    assert [c.id for c in WtaCase] == [c.id for c in catalog.cases]
    for case in catalog.cases:
        member = WtaCase.by_id(case.id)
        assert member.case_class.label == case.case_class
        assert member.severity.label == case.severity
        assert member.remedy == case.remedy
        assert member.exit_code == catalog.classes[case.case_class]["exit_code"]
    assert CaseClass.REFUSAL.exit_code != 0 and CaseClass.ERROR.exit_code != 0
    assert CaseClass.WARNING.exit_code == 0 and CaseClass.ADOPTED.exit_code == 0
    assert {s.label for s in Severity} == set(catalog.severities)
    with pytest.raises(KeyError):
        WtaCase.by_id("WTA-NO-SUCH-CASE")


def _write(tmp_path: Path, raw: dict) -> Path:
    p = tmp_path / "cases.yaml"
    p.write_text(yaml.safe_dump(raw, sort_keys=False), encoding="utf-8")
    return p


def test_lint_refuses_an_entry_outside_the_vocabulary(tmp_path):
    raw = yaml.safe_load(gen_catalog.CATALOG.read_text(encoding="utf-8"))
    bad = dict(raw["cases"][0], id="wta-lower", severity="catastrophic", invariant="Nope", seeded_by=[])
    raw["cases"].append(bad)
    raw["cases"].append(dict(raw["cases"][1]))  # duplicate id
    with pytest.raises(gen_catalog.CatalogError) as e:
        gen_catalog.load(_write(tmp_path, raw))
    text = str(e.value)
    for expected in ("missing seeded_by", "duplicate id"):
        assert expected in text, text
    raw["cases"] = raw["cases"][:-2] + [dict(bad, seeded_by=["MAN3-1"])]
    with pytest.raises(gen_catalog.CatalogError) as e:
        gen_catalog.load(_write(tmp_path, raw))
    for expected in ("id must look like", "severity 'catastrophic'", "invariant 'Nope'"):
        assert expected in str(e.value), str(e.value)


def test_adding_a_case_is_one_yaml_entry(tmp_path):
    raw = yaml.safe_load(gen_catalog.CATALOG.read_text(encoding="utf-8"))
    raw["cases"].append({
        "id": "WTA-EXAMPLE-NEW-CASE",
        "class": "warning",
        "severity": "confusing",
        "title": "an example case added by the test",
        "trigger": "the test appends it",
        "invariant": "RemediesRun",
        "effect": "nothing",
        "remedy": "run `true`, a \"quoted\" \\ remedy",
        "operations": ["show"],
        "seeded_by": ["design:worktree_engine"],
    })
    cat = gen_catalog.load(_write(tmp_path, raw))
    py, java, doc = gen_catalog.render_python(cat), gen_catalog.render_java(cat), gen_catalog.render_doc(cat)
    assert "EXAMPLE_NEW_CASE = (" in py
    assert 'EXAMPLE_NEW_CASE(\n            "WTA-EXAMPLE-NEW-CASE"' in java
    assert '\\"quoted\\" \\\\ remedy' in java
    assert "### WTA-EXAMPLE-NEW-CASE" in doc
    namespace: dict = {}
    exec(compile(py, "cases.py", "exec"), namespace)
    assert namespace["WtaCase"].by_id("WTA-EXAMPLE-NEW-CASE").remedy.endswith('\\ remedy')


def test_every_finding_read_has_exactly_one_coverage_row(coverage):
    finding_ids: list[str] = []
    for src in SOURCES:
        finding_ids += [f["id"] for f in yaml.safe_load(src.read_text(encoding="utf-8"))["findings"]]
    assert len(finding_ids) == len(set(finding_ids)), "a finding id repeats across sources"
    findings = set(finding_ids)
    rows = {k for k in coverage if not k.startswith("git:")}
    assert sorted(findings - rows) == [], "findings with no coverage row"
    assert sorted(rows - findings) == [], "coverage rows for findings no source holds"


def test_coverage_and_seeded_by_agree(catalog, coverage):
    ids = {c.id for c in catalog.cases}
    for key, mapped in coverage.items():
        for cid in mapped or []:
            assert cid in ids, f"coverage.md: {key} maps to unknown case {cid}"
    seeded: dict[str, set[str]] = {}
    for c in catalog.cases:
        for s in c.seeded_by:
            if s.startswith("design:"):
                continue
            seeded.setdefault(s, set()).add(c.id)
    for seed, cases in seeded.items():
        assert seed in coverage, f"{seed} seeds {sorted(cases)} but has no coverage row"
        assert coverage[seed] is not None, f"{seed} seeds {sorted(cases)} but coverage says not a worktree case"
        assert set(coverage[seed]) == cases, f"{seed}: coverage {sorted(coverage[seed])} != seeded_by {sorted(cases)}"
    for key, mapped in coverage.items():
        if mapped:
            assert key in seeded, f"coverage.md maps {key} to {mapped} but no case lists it in seeded_by"


def test_every_slice_git_edge_seeds_a_case(catalog, coverage):
    edges = {s.removeprefix("git:") for c in catalog.cases for s in c.seeded_by if s.startswith("git:")}
    assert sorted(SLICE_GIT_EDGES - edges) == []
    assert sorted(edges - SLICE_GIT_EDGES) == [], "a git edge outside the slice's list (add it to SLICE_GIT_EDGES)"
    for edge in RETIRED_GIT_EDGES:
        assert coverage[f"git:{edge}"] is None, f"git:{edge} seeds only retired cases"


# ---------------------------------------------------------------------- MRC-45: the client section

CLIENT_IDS = ["SKM-WTA-UNAVAILABLE", "SKM-WTA-TIMEOUT", "SKM-WTA-CRASHED", "SKM-WTA-NOT-JSON",
              "SKM-WTA-DISAGREES", "SKM-WTA-UNKNOWN-CASE"]


def test_the_client_section_names_the_six_client_cases_with_exit_21(catalog):
    """DEF-MRC43-002 / R2B-C11: both clients take their failure ids and exit code from cases.yaml."""
    from wta.cases import ClientCase
    assert [c.id for c in catalog.client_cases] == CLIENT_IDS
    assert [c.id for c in ClientCase] == CLIENT_IDS
    for c in ClientCase:
        assert c.exit_code == 21 == CaseClass.ERROR.exit_code
        assert c.title and c.remedy
        assert ClientCase.by_id(c.id) is c
    java = gen_catalog.JAVA_OUT.read_text(encoding="utf-8")
    for cid in CLIENT_IDS:
        assert f'"{cid}"' in java, cid
    assert "public enum ClientCase" in java
    doc = gen_catalog.DOC_OUT.read_text(encoding="utf-8")
    assert "## Client cases" in doc and all(f"### {cid}" in doc for cid in CLIENT_IDS)


def test_mrc45_cases_are_gone_from_the_catalog():
    """MRC-49 retired them; MRC-50 deleted them once both clients stopped naming them."""
    for cid in ("WTA-CHANGED-DURING-OP", "WTA-TRASH-CROSS-DEVICE", "WTA-TRASH-RESTORE-BLOCKED"):
        with pytest.raises(KeyError):
            WtaCase.by_id(cid)


def test_client_cases_carry_a_remedy_per_client() -> None:
    """R2C-C6 (moved from the retired test_regression_step2c.py): skt reads SKT_WTA, Java
    SKILL_MANAGER_WTA; each client's remedy names its own."""
    from wta.cases import ClientCase
    for c in ClientCase:
        assert set(c.remedies) == {"java", "skt"}, c
        assert c.remedy == c.remedies["skt"] and c.remedy_for("java") == c.remedies["java"]
        assert "SKILL_MANAGER_WTA" not in c.remedies["skt"], c
        assert "SKT_WTA" not in c.remedies["java"], c
    assert "SKT_WTA" in ClientCase.UNAVAILABLE.remedies["skt"]
    assert "SKILL_MANAGER_WTA" in ClientCase.UNAVAILABLE.remedies["java"]
    java = gen_catalog.JAVA_OUT.read_text(encoding="utf-8")
    assert "remedyFor" in java and "remedySkt" in java


# ---------------------------------------------------------------------- MRC-49: retired cases and outcomes

RETIRED_BY_MRC49 = {
    "WTA-WORK-UNCOMMITTED", "WTA-WORK-STASH", "WTA-WT-UNACCOUNTED", "WTA-OP-INTERRUPTED",
    "WTA-OP-STEP-FAILED", "WTA-CHANGED-DURING-OP", "WTA-TRASH-HOLDS-WORK", "WTA-CACHE-NOT-JUDGED",
    "WTA-HOME-OPERATOR-FILE", "WTA-ADOPT-FULL-CLONE",
}


def test_the_cases_mrc49_retired_are_deleted_from_every_generated_file(catalog):
    """MRC-49 kept the 29 retired entries until the clients stopped naming them; MRC-50 removed
    the client references and deleted the entries in one commit. The `retired:` flag stays in
    the schema for the next retirement: MRC-56 retired WTA-HOME-NESTED (owner step-2g Q1, list
    and delete), kept until both clients stop naming it."""
    assert [c.id for c in catalog.retired] == ["WTA-STORE-HAS-DEPENDENTS", "WTA-HOME-NESTED"]
    # MRC-58 retired WTA-STORE-HAS-DEPENDENTS (DEF-MRC56-002: a repository's users are listed)
    assert "--shared" in WtaCase.by_id("WTA-STORE-HAS-DEPENDENTS").trigger
    assert "alternates" not in WtaCase.by_id("WTA-STORE-HAS-DEPENDENTS").trigger
    assert WtaCase.by_id("WTA-HOME-NESTED").retired and not WtaCase.by_id("WTA-DIR-UNREADABLE").retired
    assert WtaCase.by_id("WTA-DIR-UNREADABLE").case_class is CaseClass.REFUSAL
    ids = {c.id for c in catalog.cases}
    java = gen_catalog.JAVA_OUT.read_text(encoding="utf-8")
    doc = gen_catalog.DOC_OUT.read_text(encoding="utf-8")
    py = gen_catalog.PY_OUT.read_text(encoding="utf-8")
    for cid in RETIRED_BY_MRC49:
        assert cid not in ids
        assert f'"{cid}"' not in java and f'"{cid}"' not in py and f"### {cid}" not in doc
    assert "boolean retired()" in java or "public boolean retired()" in java
    assert not WtaCase.by_id("WTA-PLAN-CHANGED").retired


def test_the_new_cases_and_the_announced_outcome(catalog):
    from wta.cases import OUTCOMES
    assert list(OUTCOMES) == ["ok", "announced", "refused", "error"]
    assert {k: v[0] for k, v in OUTCOMES.items()} == {"ok": 0, "announced": 0, "refused": 20, "error": 21}
    assert list(catalog.outcomes) == list(OUTCOMES)
    for cid, cls in (("WTA-PLAN-CHANGED", CaseClass.REFUSAL), ("WTA-PLAN-REQUIRED", CaseClass.REFUSAL),
                     ("WTA-BRANCH-KEPT", CaseClass.WARNING), ("WTA-STEP-FAILED", CaseClass.ERROR)):
        assert WtaCase.by_id(cid).case_class is cls
    java = gen_catalog.JAVA_OUT.read_text(encoding="utf-8")
    assert "enum Outcome" in java and "ANNOUNCED" in java
    assert "| `announced` | 0 |" in gen_catalog.DOC_OUT.read_text(encoding="utf-8") or "`announced`" in \
        gen_catalog.DOC_OUT.read_text(encoding="utf-8")


def test_lint_refuses_a_bad_retired_field_and_a_wrong_outcome_table(tmp_path):
    raw = yaml.safe_load(gen_catalog.CATALOG.read_text(encoding="utf-8"))
    raw["cases"][0]["retired"] = "yes"
    raw["outcomes"] = {k: v for k, v in raw["outcomes"].items() if k != "announced"}
    with pytest.raises(gen_catalog.CatalogError) as e:
        gen_catalog.load(_write(tmp_path, raw))
    assert "retired" in str(e.value) and "outcomes" in str(e.value), str(e.value)


def test_the_engine_lint_finds_a_retired_case_named_in_engine_code(tmp_path, catalog):
    import dataclasses
    plan_changed = next(c for c in catalog.cases if c.id == "WTA-PLAN-CHANGED")
    # No case is retired today (MRC-50 deleted MRC-49's); retire one in a copy to drive the lint.
    retiring = dataclasses.replace(catalog, cases=tuple(
        dataclasses.replace(c, retired=True) if c is plan_changed else c for c in catalog.cases))
    src = tmp_path / "wta"
    src.mkdir()
    (src / "ok.py").write_text("from .cases import WtaCase\nx = WtaCase.PLAN_REQUIRED\n")
    assert gen_catalog.engine_uses_retired(retiring, src) == []
    (src / "bad.py").write_text("x = WtaCase.PLAN_CHANGED\ny = 'WTA-PLAN-CHANGED'\n")
    found = gen_catalog.engine_uses_retired(retiring, src)
    assert len(found) == 2 and "WTA-PLAN-CHANGED" in found[0], found
    assert gen_catalog.engine_uses_retired(catalog) == []  # the real engine names none
