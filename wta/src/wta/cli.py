"""``wta``: the worktree engine's command line. Every outcome is one JSON document on stdout.

    wta list        --store S
    wta add         (--store S | --store-root R --url U) --home-id H --path P [--from REF] [--branch main]
    wta remove      (--checkout P | --store S (--worktree P | --home-id H))   [--yes --plan D]
    wta release     (--checkout P | --store S (--worktree P | --home-id H))   [--yes --plan D]
    wta close-out   (--home DIR [--home-id H] | --worktree P) [--check]       [--yes --plan D]
    wta prune       --store S [--gone P ...]
    wta move-detect --store S [--search DIR ...] [--repair]
    wta manifest    --root DIR [--out FILE]

remove, release and close-out ANNOUNCE without --yes: they delete nothing and answer outcome
``announced`` (exit 0) with the exact deletion set, a warning and the plan digest. ``--yes --plan
<digest>`` deletes exactly that set, or nothing (WTA-PLAN-CHANGED). A bare --yes is refused
(WTA-PLAN-REQUIRED). Nothing ever prompts. See wta/README.md and docs/wta-cases.md.

The exit code is the outcome's: 0 ok or announced (warnings included), 20 refused, 21 error.
"""

from __future__ import annotations

import argparse
import json
import sys
import traceback
from typing import Any

from wta import git, ops, plan
from wta.cases import WtaCase
from wta.outcome import Report, Stop, refuse


class _Parser(argparse.ArgumentParser):
    """Strict (MRC-53): no option abbreviations (`--ye --pl D` is USAGE-INVALID, never `--yes
    --plan D`: R2F-C2/C3), and nothing is printed -- help is the JSON document's (DEF-MRC52-001)."""

    def __init__(self, *args: Any, **kwargs: Any) -> None:
        kwargs["allow_abbrev"] = False
        super().__init__(*args, **kwargs)

    def error(self, message: str) -> None:  # noqa: D401 - argparse hook
        raise refuse(WtaCase.USAGE_INVALID, self.prog, message)

    def print_help(self, file: Any = None) -> None:  # argparse's -h prints, then exits: answer in JSON instead
        raise _HelpShown(self.prog, self.format_help())

    def print_usage(self, file: Any = None) -> None:
        raise _HelpShown(self.prog, self.format_usage())

    def exit(self, status: int = 0, message: str | None = None) -> None:
        if status == 0:
            raise _HelpShown()
        raise refuse(WtaCase.USAGE_INVALID, self.prog, (message or "").strip())


class _HelpShown(Exception):
    def __init__(self, prog: str = "wta", text: str = "") -> None:
        super().__init__(prog)
        self.prog = prog
        self.text = text


def _confirm(s: argparse.ArgumentParser) -> None:
    s.add_argument("--yes", action="store_true", help="delete: confirm the announcement named by --plan")
    s.add_argument("--plan", help="the plan digest of the announcement you read (with --yes)")


def _parser() -> _Parser:
    p = _Parser(prog="wta", description="The worktree engine. Every outcome is JSON with success, an announcement "
                "or a catalog case.")
    p.add_argument("--pretty", action="store_true", help="indent the JSON")
    sub = p.add_subparsers(dest="verb", parser_class=_Parser, required=True)

    s = sub.add_parser("list", help="every registration, record and namespace of a store (read only)")
    s.add_argument("--store", required=True)

    s = sub.add_parser("add", help="add a worktree for a home on refs/heads/home/<home-id>/<branch>")
    s.add_argument("--store")
    s.add_argument("--store-root")
    s.add_argument("--url", help="the source repository; the store is created from it when missing")
    s.add_argument("--home-id", required=True)
    s.add_argument("--path", required=True)
    s.add_argument("--from", dest="start", help="the commit a NEW home branch starts at (default origin/HEAD)")
    s.add_argument("--branch", default="main")
    s.add_argument("--home", help="the home directory, recorded for close-out")

    for verb, text in (("remove", "announce, then delete, a home's worktree; its namespace branches stay"),
                       ("release", "announce, then delete, a home's worktree, namespace branches and record; "
                                   "the store too when no other home holds anything in it")):
        s = sub.add_parser(verb, help=text)
        s.add_argument("--checkout")
        s.add_argument("--store")
        s.add_argument("--worktree", help="with --store: the recorded path (or id) of the registration")
        s.add_argument("--home-id")
        _confirm(s)

    s = sub.add_parser("close-out", help="announce, then delete, a whole home (--home) or one worktree (--worktree)")
    s.add_argument("--home")
    s.add_argument("--home-id", help="with --home: a home id whose namespace goes too (beyond the records)")
    s.add_argument("--worktree", help="close out one worktree: its directory, and its branch when no other "
                   "worktree uses it")
    s.add_argument("--check", action="store_true", help="announce only (the default without --yes)")
    _confirm(s)

    s = sub.add_parser("prune", help="forget registrations the operator names gone, never store-wide")
    s.add_argument("--store")
    s.add_argument("--gone", action="append", help="recorded path (or id) of a registration gone for good; repeatable")

    s = sub.add_parser("move-detect", help="find moved worktrees among stale registrations; --repair re-links them")
    s.add_argument("--store", required=True)
    s.add_argument("--search", action="append", help="a directory to search for moved checkouts; repeatable")
    s.add_argument("--repair", action="store_true")

    s = sub.add_parser("manifest", help="digest every file under a directory (what a build wrote)")
    s.add_argument("--root", required=True)
    s.add_argument("--out")
    return p


VERBS = {
    "list": ops.do_list,
    "add": ops.do_add,
    "remove": lambda a, r: plan.run_verb("remove", a, r),
    "release": lambda a, r: plan.run_verb("release", a, r),
    "close-out": lambda a, r: plan.run_verb("close-out", a, r),
    "prune": ops.do_prune,
    "move-detect": ops.do_move_detect,
    "manifest": ops.do_manifest,
}


def execute(argv: list[str]) -> tuple[Report, bool]:
    """Run one command; never raises. Returns the report and whether --pretty was asked."""
    report = Report(argv[0] if argv and not argv[0].startswith("-") else "wta")
    pretty = False
    try:
        args = _parser().parse_args(argv)
        pretty = args.pretty
        report.verb = args.verb
        git.check_version()
        VERBS[args.verb](args, report)
    except _HelpShown as shown:
        report.result = {"help": shown.text or _parser().format_help(), "prog": shown.prog}
    except Stop as stop:
        report.findings += stop.findings
        if stop.result is not None:
            report.result = stop.result
    except Exception as exc:  # an engine fault is still an outcome, never a traceback
        report.add(WtaCase.STEP_FAILED, report.verb, f"internal: {type(exc).__name__}: {exc}")
        report.result.setdefault("trace", traceback.format_exc().splitlines()[-6:])
    return report, pretty


def main(argv: list[str] | None = None) -> int:
    report, pretty = execute(list(sys.argv[1:] if argv is None else argv))
    doc = report.to_json()
    sys.stdout.write(json.dumps(doc, indent=2 if pretty else None, default=str) + "\n")
    text = doc["result"].get("text") if isinstance(doc.get("result"), dict) else None
    if text and sys.stderr.isatty():  # the announcement's human block, for a person at a terminal
        sys.stderr.write(text + "\n")
    return doc["exit_code"]


def as_json(argv: list[str]) -> dict[str, Any]:
    return execute(argv)[0].to_json()


if __name__ == "__main__":
    raise SystemExit(main())
