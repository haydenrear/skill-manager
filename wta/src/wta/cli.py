"""``wta``: the worktree engine's command line. Every outcome is one JSON document on stdout.

    wta list        --store S
    wta add         (--store S | --store-root R --url U) --home-id H --path P [--from REF] [--branch main]
    wta remove      (--checkout P | --store S (--worktree P | --home-id H)) [--gone] [--manifest M]
    wta release     (--checkout P | --store S (--worktree P | --home-id H)) [--gone] [--manifest M]
    wta prune       --store S [--gone P ...]
    wta prune       --trash (--store S | --root T) [--older-than DAYS] [--force]   (the only verb that empties the
                                                                                  trash; it keeps an entry holding
                                                                                  the only copy of anything)
    wta move-detect --store S [--search DIR ...] [--repair]
    wta close-out   --home DIR [--manifest M] [--home-id H] [--check [--offline] [--fast]] [--trash-root T]
    wta trash       list (--store S | --root T)
    wta trash       restore OP_ID (--store S | --root T)
    wta journal     --store S [--abandon | --resume]
    wta adopt       DIR (--store S | --store-root R [--url U]) --home-id H [--record F | --source U --commit C]
    wta manifest    --root DIR [--out FILE]

The exit code is the outcome's: 0 ok (warnings included), 20 refused, 21 error.
See wta/README.md and docs/wta-cases.md.
"""

from __future__ import annotations

import argparse
import json
import sys
import traceback
from typing import Any

from wta import adopt, git, ops, trash
from wta.cases import WtaCase
from wta.outcome import Report, Stop, refuse


class _Parser(argparse.ArgumentParser):
    def error(self, message: str) -> None:  # noqa: D401 - argparse hook
        raise refuse(WtaCase.USAGE_INVALID, self.prog, message)

    def exit(self, status: int = 0, message: str | None = None) -> None:
        if status == 0:
            raise _HelpShown()
        raise refuse(WtaCase.USAGE_INVALID, self.prog, (message or "").strip())


class _HelpShown(Exception):
    pass


def _parser() -> _Parser:
    p = _Parser(prog="wta", description="The worktree engine. Every outcome is JSON with success or a catalog case.")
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

    for verb, text in (("remove", "remove a home's worktree; its namespace refs stay"),
                       ("release", "drop a home's hold: its worktree, namespace refs and record; the store too when unused")):
        s = sub.add_parser(verb, help=text)
        s.add_argument("--checkout")
        s.add_argument("--store")
        s.add_argument("--worktree", help="with --store: the recorded path (or id) of the registration")
        s.add_argument("--home-id")
        s.add_argument("--gone", action="store_true",
                       help="the operator says the worktree's missing directory is gone for good (not moved)")
        s.add_argument("--manifest", help="files a declared build wrote (wta manifest); only those are regenerable")
        s.add_argument("--trash-root", help="where what is deleted goes (default: the store's trash root)")

    s = sub.add_parser("prune", help="forget registrations the operator names gone, never store-wide; "
                       "--trash: empty the trash of entries older than --older-than days")
    s.add_argument("--store")
    s.add_argument("--gone", action="append", help="recorded path (or id) of a registration gone for good; repeatable")
    s.add_argument("--trash-root", help="where what is deleted goes (default: the store's trash root)")
    s.add_argument("--trash", action="store_true", help="delete trash entries older than --older-than days")
    s.add_argument("--older-than", type=float, help="with --trash: days (default 14)")
    s.add_argument("--force", action="store_true",
                   help="with --trash: delete entries that hold the only copy of something too (and say what went)")
    s.add_argument("--root", help="with --trash: a trash root (default: the store's)")

    s = sub.add_parser("move-detect", help="find moved worktrees among stale registrations; --repair re-links them")
    s.add_argument("--store", required=True)
    s.add_argument("--search", action="append", help="a directory to search for moved checkouts; repeatable")
    s.add_argument("--repair", action="store_true")

    s = sub.add_parser("close-out", help="prove a home holds nothing unique, then delete it (--check: decide only)")
    s.add_argument("--home", required=True)
    s.add_argument("--manifest")
    s.add_argument("--home-id")
    s.add_argument("--check", action="store_true")
    s.add_argument("--offline", action="store_true",
                   help="with --check: ask no remote and fetch nothing; a commit local data does not prove held is at risk")
    s.add_argument("--fast", action="store_true",
                   help="with --check: --offline, and the home's cache/ is not judged (WTA-CACHE-NOT-JUDGED); for status")
    s.add_argument("--trash-root", help="where the home and what it held go (default: beside its first store)")

    s = sub.add_parser("trash", help="list or restore what destructive verbs moved into the trash")
    s.add_argument("action", choices=["list", "restore"])
    s.add_argument("op_id", nargs="?")
    s.add_argument("--store")
    s.add_argument("--root", help="a trash root (default: the store's)")

    s = sub.add_parser("journal", help="show an interrupted operation's journal; --abandon drops it (kept in the trash)")
    s.add_argument("--store", required=True)
    s.add_argument("--abandon", action="store_true")
    s.add_argument("--resume", action="store_true", help="finish an interrupted act from its journal (MRC-47)")
    s.add_argument("--trash-root")

    s = sub.add_parser("adopt", help="take an existing clone, or a copied unit with provenance, into the store as "
                       "a worktree at the same path")
    s.add_argument("dir", help="the clone or copied unit directory")
    s.add_argument("--store")
    s.add_argument("--store-root")
    s.add_argument("--url", help="the source repository (default: the clone's origin, or the provenance's source)")
    s.add_argument("--home-id", required=True)
    s.add_argument("--branch", default="main", help="a copied unit's branch name in the home's namespace")
    s.add_argument("--home", help="the home directory, recorded for close-out")
    s.add_argument("--record", help="a copied unit's provenance: an installed record (origin + gitHash)")
    s.add_argument("--source", help="a copied unit's source repository URL")
    s.add_argument("--commit", help="the commit a copied unit was installed at")

    s = sub.add_parser("manifest", help="digest every file under a directory (what a build wrote)")
    s.add_argument("--root", required=True)
    s.add_argument("--out")
    return p


VERBS = {
    "list": ops.do_list,
    "add": ops.do_add,
    "remove": lambda a, r: ops.do_remove(a, r, release=False),
    "release": lambda a, r: ops.do_remove(a, r, release=True),
    "prune": ops.do_prune,
    "move-detect": ops.do_move_detect,
    "close-out": ops.do_close_out,
    "manifest": ops.do_manifest,
    "adopt": adopt.do_adopt,
    "trash": trash.do_trash,
    "journal": ops.do_journal,
}


def execute(argv: list[str], *, replaying: bool = False) -> tuple[Report, bool]:
    """Run one command; never raises. Returns the report and whether --pretty was asked."""
    report = Report(argv[0] if argv and not argv[0].startswith("-") else "wta")
    pretty = False
    try:
        args = _parser().parse_args(argv)
        pretty = args.pretty
        report.verb = args.verb
        args.argv = [a for a in argv if a != "--pretty"]
        args.replay = (lambda av: execute(av, replaying=True)[0]) if not replaying else (lambda av: Report("noop"))
        git.check_version()
        VERBS[args.verb](args, report)
    except _HelpShown:
        report.result = {"help": _parser().format_help()}
    except Stop as stop:
        report.findings += stop.findings
    except Exception as exc:  # an engine fault is still an outcome, never a traceback
        report.add(WtaCase.OP_STEP_FAILED, report.verb, f"internal: {type(exc).__name__}: {exc}",)
        report.result.setdefault("trace", traceback.format_exc().splitlines()[-6:])
    return report, pretty


def main(argv: list[str] | None = None) -> int:
    report, pretty = execute(list(sys.argv[1:] if argv is None else argv))
    doc = report.to_json()
    sys.stdout.write(json.dumps(doc, indent=2 if pretty else None, default=str) + "\n")
    return doc["exit_code"]


def as_json(argv: list[str]) -> dict[str, Any]:
    return execute(argv)[0].to_json()


if __name__ == "__main__":
    raise SystemExit(main())
