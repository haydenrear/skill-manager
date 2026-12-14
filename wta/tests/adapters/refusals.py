"""THE table: today's refusal text and exit codes -> catalog case ids.

One row per thing today's commands say when they decline. A row matches when its adapter
is ``*`` or the outcome's adapter, and its regex finds a reason line (or, failing reason
lines, the whole output). Every matching row tags the refusal, so one refusal that names
two things gets two cases.

``case`` is a WTA-* id from wta/catalog/cases.yaml, or ``None`` for a refusal that is not
a worktree case (``label`` then says which: the operation did not apply to this state, or
the command declined for a reason outside the catalog's scope). A refusal no row matches is
UNMAPPED, and the report lists it with its text: it is a finding about either the table or
the catalog.

The test ``test_refusal_table_names_only_catalog_cases`` keeps every ``case`` a real id.
"""

from __future__ import annotations

import re
from dataclasses import dataclass


@dataclass(frozen=True)
class Row:
    id: str
    adapter: str  # adapter name, or "*"
    pattern: str
    case: str | None
    label: str = ""


TABLE: tuple[Row, ...] = (
    # --- custody: work that exists only here. MRC-49 retired these cases (wta judges no work) and
    # MRC-50 deleted them from the catalog: the rows still recognise the old refusal text, naming no case.
    Row("R01", "*", r"carries commits past the installed baseline", "WTA-SYNC-PIN-DISCARDS-COMMITS"),
    Row("R02", "*", r"local name\(s\) hold commits that no remote|exist only here|no remote holds|commit\(s\) on \S+ that .* lacks|unpushed|unpublished|not pushed", None, "a work judgement MRC-49 retired (WTA-WORK-UNPUSHED-BRANCH; deleted by MRC-50): wta no longer names it"),
    Row("R03", "*", r"stash", None, "a work judgement MRC-49 retired (WTA-WORK-STASH; deleted by MRC-50): wta no longer names it"),
    Row("R04", "*", r"reflog", None, "a work judgement MRC-49 retired (WTA-WORK-REFLOG-ONLY; deleted by MRC-50): wta no longer names it"),
    Row("R05", "*", r"detached", None, "a work judgement MRC-49 retired (WTA-WORK-DETACHED-COMMITS; deleted by MRC-50): wta no longer names it"),
    Row("R06", "*", r"uncommitted|modified|held-back edit|has local changes|local edit|dirty|edited", None, "a work judgement MRC-49 retired (WTA-WORK-UNCOMMITTED; deleted by MRC-50): wta no longer names it"),
    Row("R07", "*", r"untracked", None, "a work judgement MRC-49 retired (WTA-WORK-UNTRACKED-FILE; deleted by MRC-50): wta no longer names it"),
    # --- git cannot answer ----------------------------------------------------------
    Row("R08", "*", r"not a readable git repository|not a git repository", "WTA-REPO-UNREADABLE"),
    Row("R09", "*", r"broken ref|cannot read (the )?ref|unreadable ref", "WTA-REF-UNREADABLE"),
    Row("R10", "*", r"cannot say|git cannot answer|git .* failed", "WTA-GIT-QUERY-FAILED"),
    # --- worktrees ------------------------------------------------------------------
    Row("R11", "*", r"not where git recorded it|worktree repair", "WTA-WT-MOVED"),
    Row("R12", "*", r"git worktree\(s\) of it exist|worktrees? of it|would lose their object store", "WTA-STORE-HAS-DEPENDENTS"),
    Row("R13", "*", r"locked", "WTA-WT-LOCKED"),
    # --- records --------------------------------------------------------------------
    Row("R14", "*", r"record cannot be read|cannot be parsed|installed record", "WTA-REC-UNREADABLE"),
    # --- skt sweep's own skip reasons (sweep.py) -------------------------------------
    Row("R15", "skt-sweep", r"not contained|no evidence .* landed", None, "a work judgement MRC-49 retired (WTA-WORK-UNPUSHED-BRANCH; deleted by MRC-50): wta no longer names it"),
    Row("R16", "skt-sweep", r"stash entr", None, "a work judgement MRC-49 retired (WTA-WORK-STASH; deleted by MRC-50): wta no longer names it"),
    Row("R17", "skt-sweep", r"missing .*pointer|\.git pointer|integrity", "WTA-WT-MISSING"),
    # --- not a worktree case: the operation did not apply to this state ----------------
    Row("P01", "*", r"unit not found|not installed|no such unit|is not installed|nothing to release|no mono-repo", None, "precondition: not installed here"),
    Row("P02", "*", r"not a home|is not a Skill Manager home|does not exist", None, "precondition: no home there"),
    Row("P03", "close-out", r"removed-upstream|not in the source home", None, "close-out: unit absent from the destination (not a worktree case)"),
    Row("P06", "close-out", r"would-update|a sync fast-forwards it", None, "close-out: the destination is behind the source copy (not a worktree case)"),
    Row("P07", "*", r"would-create|would-merge|not in the destination home", None, "close-out: a unit differs from the destination home (not a worktree case)"),
    Row("P05", "skt-sweep", r"nothing to sweep", None, "precondition: no ticket worktree to sweep"),
    Row("P04", "*", r"would be lost if it were removed now", None, "close-out: summary line (the per-item lines carry the case)"),
)

_COMPILED = [(r, re.compile(r.pattern, re.IGNORECASE)) for r in TABLE]


@dataclass(frozen=True)
class Tag:
    row: str
    case: str | None
    label: str


#: The engine (MRC-30) names its case: a reason that is exactly a catalog id is that case,
#: and needs no row. An id the catalog does not hold stays UNMAPPED -- a finding.
ENGINE_REASON = re.compile(r"^WTA-[A-Z0-9]+(?:-[A-Z0-9]+)+$")


def _engine_tags(reasons: list[str]) -> list[Tag] | None:
    if not reasons or not all(ENGINE_REASON.match(r) for r in reasons):
        return None
    from wta.cases import WtaCase
    known = {c.id for c in WtaCase}
    return [Tag("ENGINE", r, r) for r in dict.fromkeys(reasons) if r in known]


def classify(adapter: str, reasons: list[str], output: str) -> list[Tag]:
    """Every row that matches the refusal. Empty means UNMAPPED."""
    engine = _engine_tags(reasons)
    if engine is not None:
        return engine
    texts = reasons or [output]
    tags: list[Tag] = []
    for row, rx in _COMPILED:
        if row.adapter not in ("*", adapter):
            continue
        if any(rx.search(t) for t in texts):
            tags.append(Tag(row.id, row.case, row.label or (row.case or "")))
    # A summary-only match is not a mapping: the refusal said nothing we can name.
    if tags and all(t.row == "P04" for t in tags):
        return []
    return tags
