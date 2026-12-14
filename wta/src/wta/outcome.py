"""Outcomes: every verb ends in one JSON document carrying success, an announcement, or catalog cases.

A *finding* is one catalog case met by an operation, with what it is about (``subject``),
the evidence (``detail``) and the remedy, its placeholders filled in. An operation that
meets a refusal or an error stops by raising :class:`Stop`; the CLI renders the outcome.

    {"wta": 1, "verb": "remove", "outcome": "ok" | "announced" | "refused" | "error",
     "exit_code": 0 | 20 | 21,
     "cases": [{"id", "class", "severity", "title", "subject", "detail", "remedy"}, ...],
     "result": {...verb-specific...}}

The exit code is the class's (wta/catalog/cases.yaml ``classes:``): 20 when any case is a
refusal, else 21 when any is an error, else 0. ``announced`` (MRC-49) is a destructive verb run
without ``--yes``: it deleted nothing, exits 0, and its result names what ``--yes --plan
<digest>`` would delete (catalog ``outcomes:``).
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from wta.cases import CaseClass, WtaCase

SCHEMA = 1


@dataclass
class Finding:
    case: WtaCase
    subject: str = ""
    detail: str = ""
    fill: dict[str, str] = field(default_factory=dict)

    def __post_init__(self) -> None:
        # MRC-49: a retired case stays in the catalog for the clients, but the engine never meets it.
        if self.case.retired:
            raise RuntimeError(f"the engine tried to emit the retired case {self.case.id}")

    def remedy(self) -> str:
        text = self.case.remedy
        for key, value in self.fill.items():
            if value:
                text = text.replace(f"<{key}>", value)
        return text

    def to_json(self) -> dict[str, Any]:
        return {
            "id": self.case.id,
            "class": self.case.case_class.label,
            "severity": self.case.severity.label,
            "title": self.case.title,
            "subject": self.subject,
            "detail": self.detail,
            "remedy": self.remedy(),
        }


class Stop(Exception):
    """Raised to end an operation with one or more refusal/error findings."""

    def __init__(self, findings: list[Finding] | Finding, result: dict[str, Any] | None = None) -> None:
        self.findings = findings if isinstance(findings, list) else [findings]
        #: what the outcome's ``result`` carries (WTA-PLAN-CHANGED: the new announcement)
        self.result = result
        super().__init__("; ".join(f"{f.case.id} {f.subject}" for f in self.findings))


def refuse(case: WtaCase, subject: str = "", detail: str = "", **fill: str) -> Stop:
    return Stop(Finding(case, subject, detail, dict(fill)))


@dataclass
class Report:
    verb: str
    findings: list[Finding] = field(default_factory=list)
    result: dict[str, Any] = field(default_factory=dict)
    #: MRC-49: a destructive verb without --yes: it named its deletion set and deleted nothing
    announced: bool = False

    def add(self, case: WtaCase, subject: str = "", detail: str = "", **fill: str) -> None:
        self.findings.append(Finding(case, subject, detail, dict(fill)))

    @property
    def outcome(self) -> str:
        classes = {f.case.case_class for f in self.findings}
        if CaseClass.REFUSAL in classes:
            return "refused"
        if CaseClass.ERROR in classes:
            return "error"
        return "announced" if self.announced else "ok"

    @property
    def exit_code(self) -> int:
        classes = {f.case.case_class for f in self.findings}
        if CaseClass.REFUSAL in classes:
            return CaseClass.REFUSAL.exit_code
        if CaseClass.ERROR in classes:
            return CaseClass.ERROR.exit_code
        return 0

    def to_json(self) -> dict[str, Any]:
        # Refusals and errors first, so cases[0] is what stopped the operation.
        rank = {CaseClass.REFUSAL: 0, CaseClass.ERROR: 1, CaseClass.WARNING: 2, CaseClass.ADOPTED: 3}
        ordered = sorted(self.findings, key=lambda f: rank[f.case.case_class])
        seen: set[tuple[str, str, str]] = set()
        cases = []
        for f in ordered:
            key = (f.case.id, f.subject, f.detail)
            if key not in seen:
                seen.add(key)
                cases.append(f.to_json())
        return {"wta": SCHEMA, "verb": self.verb, "outcome": self.outcome, "exit_code": self.exit_code,
                "cases": cases, "result": self.result}
