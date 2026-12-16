"""The one interface every product adapter implements.

An adapter turns "run this product operation against this world" into a process and an
:class:`Outcome`. The property machine never knows which product it drives: today's
commands (``today.py``) and, from MRC-30, the engine (``wta``) sit behind the same three
members, so the same rules, oracle and report measure both.
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any


@dataclass(frozen=True)
class Target:
    """One concrete invocation an adapter can make in the current world."""

    label: str  # human-readable, used in the step log and the report
    args: tuple[Any, ...] = ()


@dataclass
class Outcome:
    adapter: str
    target: str
    argv: list[str]
    exit_code: int
    output: str
    #: True when the operation declined to do what was asked (exit != 0, or a sweep that
    #: skipped every candidate). A refusal is judged too: a refusal that lost work is a
    #: violation.
    refused: bool
    #: the refusal's own reasons (lines), for the mapping table
    reasons: list[str] = field(default_factory=list)
    #: what the harness did after the product answered (e.g. the close-out consumer
    #: removing a home the verdict called safe)
    followed_by: str = ""
    #: MRC-45: work a writer made WHILE the operation ran (the snapshot before it cannot
    #: hold it): {"kind": "file", "path", "content"} or {"kind": "commit", "repo", "sha"}.
    #: The machine judges each as it judges a loss.
    during: list = field(default_factory=list)
    #: MRC-47: what an adapter itself saw go wrong that is not a loss the snapshot can see (a
    #: restore that said ok and left a checkout git cannot read): (case, item, why)
    violations: list = field(default_factory=list)


class Adapter(ABC):
    #: stable id used in the report (e.g. "uninstall", "repo-release")
    name: str
    #: the catalog operation (wta/catalog/cases.yaml `operations:`) this adapter exercises
    operation: str

    @abstractmethod
    def targets(self, world: Any) -> list[Target]:
        """The invocations that make sense in ``world`` right now (may be empty)."""

    @abstractmethod
    def run(self, world: Any, target: Target) -> Outcome:
        """Run the operation. Must go through the world's sandbox (``world.sb``)."""
