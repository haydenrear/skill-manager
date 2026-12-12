"""wta: the worktree engine (MRC-30). The verbs are in wta.ops, the command line in wta.cli,
the case catalog in wta.cases (generated from wta/catalog/cases.yaml)."""

from wta.cases import CaseClass, Severity, WtaCase

__all__ = ["CaseClass", "Severity", "WtaCase"]
