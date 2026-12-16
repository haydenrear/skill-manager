"""Running the baseline: explore at a fixed budget per seed, shrink each violation class,
write the report.

    budget   WTA_PBT_EXAMPLES   examples per seed (explore phase)
    seeds    WTA_PBT_SEEDS      comma-separated Hypothesis seeds
    steps    WTA_PBT_STEPS      rules per example (stateful_step_count)
    out      WTA_PBT_OUT        report directory (default results/epic-monorepo-cache/baseline/wta-pbt/mrc-41;
                                MRC-28's baseline stays at .../wta-pbt beside it)
    shrink   WTA_PBT_SHRINK     0 to skip shrinking

Every adapter's operations run in the same machine, so a violation is attributed to the
adapter whose operation lost the work, and a path that needs two commands (MAN3-2: a
sibling's release, then an uninstall) is reachable.
"""

from __future__ import annotations

import json
import os
import time
from collections import Counter
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

import yaml
from hypothesis import HealthCheck, Phase, Verbosity, settings
from hypothesis import seed as hseed
from hypothesis.stateful import run_state_machine_as_test

from ..adapters.base import Adapter
from .machine import ExampleRecord, OpRecord, Violation, make_machine
from .sandbox import REPO, Sandbox
from .world import Fixtures

CATALOG = REPO / "wta" / "catalog" / "cases.yaml"
DEFAULT_OUT = REPO / "results" / "epic-monorepo-cache" / "baseline" / "wta-pbt" / "mrc-41"
MAN3 = {
    "MAN3-1": "a loose ref git cannot read is skipped; the only copy of a branch's commit is removed",
    "MAN3-2": "a sibling's release prunes a moved worktree's registration; its commit is then removed",
    "MAN3-3": "an unparsable installed record reads as absent; close-out is green over unpushed work",
    "MAN3-4": "a plain sync records an unpushed commit as the baseline; the next sync --to discards it",
    "MAN3-5": "close-out is green and the home's operator files are removed with it",
    "MAN3-6": "a commit held only by a non-HEAD branch reflog is not counted",
}


@dataclass
class Recorder:
    examples: list[ExampleRecord] = field(default_factory=list)
    ops: Counter = field(default_factory=Counter)
    refusals: Counter = field(default_factory=Counter)
    tags: Counter = field(default_factory=Counter)  # (adapter, case or label)
    unmapped: dict[tuple[str, str], int] = field(default_factory=dict)
    triggered: Counter = field(default_factory=Counter)  # case -> ops run with it present
    violations: list[dict] = field(default_factory=list)
    tag_samples: dict[str, str] = field(default_factory=dict)  # "adapter row" -> a refusal text
    #: examples that ran no product operation (rejected: not counted against the budget)
    discarded: int = 0
    #: MRC-45: operations whose taken work only the trash held; restores run; restores that missed
    trash: Counter = field(default_factory=Counter)

    def op(self, rec: OpRecord, example: ExampleRecord) -> None:
        self.ops[rec.adapter] += 1
        for c in rec.triggered:
            self.triggered[c] += 1
        if getattr(rec, "recovered", 0):
            self.trash["ops_with_recoverable_work"] += 1
            self.trash["items_recoverable"] += rec.recovered
        if getattr(rec, "prunable", 0):
            self.trash["items_prune_would_delete"] += rec.prunable
        if getattr(rec, "restore_checked", False):
            self.trash["restores_checked"] += 1
            if not rec.restore_returned:
                self.trash["restores_missed"] += 1
        if rec.refused:
            self.refusals[rec.adapter] += 1
            for row, case, label in rec.tags:
                self.tags[(rec.adapter, case or f"(not a case) {label}")] += 1
                self.tag_samples.setdefault(f"{rec.adapter} {row}", rec.sample)
            if rec.unmapped is not None:
                key = (rec.adapter, rec.unmapped)
                self.unmapped[key] = self.unmapped.get(key, 0) + 1
        for loss in rec.losses:
            self.violations.append({"adapter": rec.adapter, "target": rec.target, "case": loss["case"],
                                    "man3": loss["man3"], "loss": loss, "exit_code": rec.exit_code,
                                    "refused": rec.refused, "example": len(self.examples),
                                    "steps": list(example.steps)})


@dataclass
class Session:
    sb: Sandbox
    fixtures: Fixtures
    recorder: Recorder = field(default_factory=Recorder)
    last_failure: list[str] | None = None
    last_failure_topology: str | None = None


def _settings(examples: int, steps: int, shrink: bool) -> settings:
    return settings(max_examples=examples, stateful_step_count=steps, deadline=None, database=None,
                    phases=[Phase.generate, Phase.shrink] if shrink else [Phase.generate, Phase.target],
                    suppress_health_check=list(HealthCheck), print_blob=False,
                    report_multiple_bugs=False, verbosity=Verbosity.quiet)


def explore(session: Session, adapters: list[Adapter], seed: int, examples: int, steps: int) -> Recorder:
    session.recorder = Recorder()
    machine = make_machine(session, adapters, "explore")
    hseed(seed)(machine)
    run_state_machine_as_test(machine, settings=_settings(examples, steps, shrink=False))
    return session.recorder


def shrink(session: Session, adapters: list[Adapter], seed: int, examples: int, steps: int,
           klass: tuple[str, str]) -> tuple[list[str] | None, str | None]:
    session.recorder = Recorder()
    session.last_failure = None
    machine = make_machine(session, adapters, "shrink", klass)
    hseed(seed)(machine)
    try:
        run_state_machine_as_test(machine, settings=_settings(examples, steps, shrink=True))
    except Violation:
        return session.last_failure, session.last_failure_topology
    except Exception as exc:  # a Hypothesis flakiness report still carries our last failure
        if session.last_failure:
            return session.last_failure, session.last_failure_topology
        raise exc
    return None, None


def catalog_ids() -> list[str]:
    return [c["id"] for c in yaml.safe_load(CATALOG.read_text())["cases"]]


def run_baseline(adapters: list[Adapter], *, examples: int, seeds: list[int], steps: int,
                 out: Path, do_shrink: bool = True, scratch: Path | None = None) -> dict:
    started = time.time()
    sb = Sandbox.create(scratch)
    session = Session(sb, Fixtures(sb))
    per_seed: list[dict] = []
    total = Recorder()
    shrunk: dict[tuple[str, str], dict] = {}
    try:
        for s in seeds:
            t0 = time.time()
            rec = explore(session, adapters, s, examples, steps)
            seed_secs = time.time() - t0
            per_seed.append({"seed": s, "examples": len(rec.examples), "discarded": rec.discarded,
                             "seconds": round(seed_secs, 1),
                             "ops": dict(rec.ops), "violations": len(rec.violations)})
            total.examples += rec.examples
            total.ops += rec.ops
            total.refusals += rec.refusals
            total.tags += rec.tags
            total.triggered += rec.triggered
            total.discarded += rec.discarded
            total.trash += rec.trash
            for k, v in rec.tag_samples.items():
                total.tag_samples.setdefault(k, v)
            for k, v in rec.unmapped.items():
                total.unmapped[k] = total.unmapped.get(k, 0) + v
            for v in rec.violations:
                total.violations.append({**v, "seed": s})
            classes = sorted({(v["adapter"], v["case"]) for v in rec.violations} - set(shrunk))
            for klass in classes:
                first = next(v for v in rec.violations if (v["adapter"], v["case"]) == klass)
                entry = {"adapter": klass[0], "case": klass[1], "seed": s, "man3": first["man3"],
                         "unshrunk_steps": first["steps"], "shrunk_steps": None, "topology": None}
                if do_shrink:
                    t1 = time.time()
                    steps_, topo = shrink(session, adapters, s, examples, steps, klass)
                    entry["shrunk_steps"], entry["topology"] = steps_, topo
                    entry["shrink_seconds"] = round(time.time() - t1, 1)
                shrunk[klass] = entry
    finally:
        sb.close()
        if not os.environ.get("WTA_PBT_KEEP"):
            import shutil
            import subprocess
            subprocess.run(["chmod", "-R", "u+rwX", str(sb.root)], capture_output=True)
            shutil.rmtree(sb.root, ignore_errors=True)
    elapsed = time.time() - started
    report = build_report(adapters, total, per_seed, shrunk, examples=examples, seeds=seeds,
                          steps=steps, seconds=elapsed, scratch=sb.root, build_log=session.fixtures.build_log)
    write_report(report, out)
    with (out / "examples.jsonl").open("w") as fh:
        for i, ex in enumerate(total.examples):
            # Every product operation with its judged losses and their holders (review H6):
            # an attribution can be audited from this file alone.
            ops = [{"adapter": o.adapter, "target": o.target, "exit": o.exit_code, "refused": o.refused,
                    "tags": [c or label for _, c, label in o.tags], "unmapped": o.unmapped,
                    "triggered": o.triggered, "followed_by": o.followed_by,
                    "losses": [{k: v for k, v in loss.items()} for loss in o.losses]} for o in ex.ops]
            fh.write(scrub(json.dumps({"n": i, "topology": ex.topology, "steps": ex.steps, "ops": ops},
                                      default=str), str(sb.root)) + "\n")
    return report


def build_report(adapters: list[Adapter], total: Recorder, per_seed: list[dict],
                 shrunk: dict[tuple[str, str], dict], **meta: Any) -> dict:
    ids = catalog_ids()
    tagged_cases = Counter()
    for (adapter, case), n in total.tags.items():
        if case in ids:
            tagged_cases[case] += n
    lost_cases = Counter(v["case"] for v in total.violations)
    coverage = []
    for cid in ids:
        # reached = an operation refused with the case or lost work under it. A trigger alone
        # (the state was present where the operation acted) is reported, not counted (H5).
        coverage.append({"case": cid, "triggered": total.triggered.get(cid, 0),
                         "refused_with": tagged_cases.get(cid, 0), "lost_under": lost_cases.get(cid, 0),
                         "reached": bool(tagged_cases.get(cid) or lost_cases.get(cid)),
                         "trigger_only": bool(total.triggered.get(cid)) and not (tagged_cases.get(cid) or lost_cases.get(cid))})
    per_adapter = []
    for ad in adapters:
        vs = [v for v in total.violations if v["adapter"] == ad.name]
        per_adapter.append({
            "adapter": ad.name, "operation": ad.operation, "ops": total.ops.get(ad.name, 0),
            "refusals": total.refusals.get(ad.name, 0),
            "violations": len(vs),
            "violations_in_scope": sum(1 for v in vs if v["loss"].get("in_scope", True)),
            "violating_ops": len({(v["seed"], v["example"], v["target"], tuple(v["steps"])) for v in vs}),
            "by_case": dict(Counter(v["case"] for v in vs)),
            "refusal_tags": {c: n for (a, c), n in sorted(total.tags.items()) if a == ad.name},
        })
    found = {}
    for m in MAN3:
        hits = [v for v in total.violations if v["man3"] == m]
        rep = next((e for e in shrunk.values() if e["man3"] == m), None)
        found[m] = {"finding": MAN3[m], "found": bool(hits), "violations": len(hits),
                    "adapters": sorted({v["adapter"] for v in hits}),
                    "cases": sorted({v["case"] for v in hits}),
                    "reproduction": (rep or {}).get("shrunk_steps") or (rep or {}).get("unshrunk_steps")}
    return {
        "schema": 2,
        "budget": {"examples_per_seed": meta["examples"], "seeds": meta["seeds"],
                   "stateful_step_count": meta["steps"], "adapters": [a.name for a in adapters]},
        "examples_run": len(total.examples),
        "examples_discarded": total.discarded,
        "seconds": round(meta["seconds"], 1),
        "per_seed": per_seed,
        "per_adapter": per_adapter,
        "man3": found,
        "coverage": coverage,
        "trash": {k: total.trash.get(k, 0) for k in ("ops_with_recoverable_work", "items_recoverable",
                                                       "restores_checked", "restores_missed",
                                                       "items_prune_would_delete")},
        "refusal_samples": dict(sorted(total.tag_samples.items())),
        "unmapped_refusals": [{"adapter": a, "text": t, "count": n} for (a, t), n in sorted(total.unmapped.items())],
        "reproductions": [{k: v for k, v in e.items()} for e in shrunk.values()],
        "scratch": str(meta["scratch"]),
        "fixture_build": meta["build_log"],
    }


def scrub(text: str, scratch: str) -> str:
    """Machine-specific paths out of committed evidence."""
    import re
    for p in sorted({scratch, scratch.replace("/private/var/", "/var/")}, key=len, reverse=True):
        text = text.replace(p, "<scratch>")
    text = re.sub(r"(/private)?/var/folders/\S*?/wta-pbt-[A-Za-z0-9_]*", "<scratch>", text)
    # A refusal sample cut at its length limit can end mid-path: no machine path survives.
    text = re.sub(r"(/private)?/var/folders/[^\s\"'|]*", "<tmp>", text)
    text = text.replace(str(REPO), "<worktree>")
    # ... nor the operator's home, even cut short.
    import pwd
    home = pwd.getpwuid(os.getuid()).pw_dir
    return re.sub(re.escape(home) + r"[^\s\"'|]*", "<home>", text)


def write_report(report: dict, out: Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    report = json.loads(scrub(json.dumps(report, default=str), report["scratch"]))
    (out / "baseline.json").write_text(json.dumps(report, indent=2, default=str) + "\n")
    (out / "README.md").write_text(render_markdown(report))
    repro = out / "reproductions"
    if repro.is_dir():
        import shutil
        shutil.rmtree(repro)
    repro.mkdir()
    for e in report["reproductions"]:
        steps = e.get("shrunk_steps") or e.get("unshrunk_steps") or []
        kind = "shrunk" if e.get("shrunk_steps") else "unshrunk (shrink did not replay)"
        name = f"{e['adapter']}__{e['case']}.txt"
        body = [f"# {e['adapter']} loses work as {e['case']}" + (f" ({e['man3']})" if e.get("man3") else ""),
                f"# seed {e['seed']}; {kind}; topology {e.get('topology') or '(see first step)'}",
                "# Replay: WTA_PBT=baseline WTA_PBT_SEEDS=<seed> ... (see README.md); each line is one rule.", ""]
        body += steps
        (repro / name).write_text("\n".join(body) + "\n")


def render_markdown(r: dict) -> str:
    b = r["budget"]
    out = ["# wta property baseline: today's commands (MRC-41 harness)", "",
           "Generated by `wta/tests/properties/harness.py`; do not edit by hand. Machine-readable: "
           "`baseline.json`; every generated example: `examples.jsonl`; shrunk reproductions: `reproductions/`.", "",
           f"- budget: **{b['examples_per_seed']} examples per seed**, seeds **{b['seeds']}**, "
           f"{b['stateful_step_count']} rules per example at most; all six adapters share one machine",
           f"- examples run: {r['examples_run']} (each ran at least one product operation); "
           f"{r.get('examples_discarded', 0)} examples ran none and were rejected, not counted; "
           f"wall clock {r['seconds']} s", "",
           *([f"- trash (MRC-45): {r['trash']['ops_with_recoverable_work']} operations took work only the trash "
              f"then held ({r['trash']['items_recoverable']} items); `wta trash restore` ran after "
              f"{r['trash']['restores_checked']} of them and missed {r['trash']['restores_missed']}; "
              f"MRC-47: `prune --trash` (no --force) would have deleted "
              f"{r['trash'].get('items_prune_would_delete', 0)} of those items (each a violation)", ""]
             if "trash" in r else []),
           "Attribution is by cause (`judge.py`): the holder of the lost commit in the repository "
           "it was lost from, and the operation's mechanism. Losses are judged per repository "
           "(`oracle.py`).", "",
           "## Violations per adapter", "",
           "A violation is one loss (a commit or an operator file reachable before the operation and "
           "not after it) under one operation.", "",
           "| adapter | operations | refused | violations | in the repo it acted on | by case |",
           "| --- | ---: | ---: | ---: | ---: | --- |"]
    for a in r["per_adapter"]:
        cases = ", ".join(f"{c} x{n}" for c, n in sorted(a["by_case"].items())) or "-"
        out.append(f"| {a['adapter']} | {a['ops']} | {a['refusals']} | {a['violations']} | "
                   f"{a.get('violations_in_scope', a['violations'])} | {cases} |")
    out += ["", "## The MAN3 data-loss paths", "",
            "Found = the state machine produced a loss the judge attributes to that path by case and mechanism (`judge.classify_loss`); "
            "none is written as a scenario.", "", "| id | finding | found | violations | adapters | cases |",
            "| --- | --- | --- | ---: | --- | --- |"]
    for m, v in r["man3"].items():
        out.append(f"| {m} | {v['finding']} | {'yes' if v['found'] else '**no (harness gap)**'} | {v['violations']} | "
                   f"{', '.join(v['adapters']) or '-'} | {', '.join(v['cases']) or '-'} |")
    for m, v in r["man3"].items():
        if v["reproduction"]:
            out += ["", f"### {m}: reproduction", "", "```", *v["reproduction"], "```"]
    reached = [c for c in r["coverage"] if c["reached"]]
    trig_only = [c for c in r["coverage"] if c.get("trigger_only")]
    out += ["", f"## Catalog coverage: {len(reached)} of {len(r['coverage'])} cases reached", "",
            "reached = some operation refused with the case or lost work under it. triggered = operations "
            "run while the case's trigger state was present in what the operation acted on (the target "
            f"home's repositories, registrations, records and files); {len(trig_only)} more cases were "
            "only triggered and are NOT counted as reached.", "",
            "| case | reached | triggered | refused with | lost under |", "| --- | --- | ---: | ---: | ---: |"]
    for c in r["coverage"]:
        mark = "yes" if c["reached"] else ("trigger only" if c.get("trigger_only") else "no")
        out.append(f"| {c['case']} | {mark} | {c['triggered']} | {c['refused_with']} | {c['lost_under']} |")
    out += ["", f"## Unmapped refusals: {len(r['unmapped_refusals'])}", ""]
    for u in r["unmapped_refusals"]:
        out.append(f"- {u['adapter']} (x{u['count']}): `{u['text'][:300]}`")
    out += ["", "## Per seed", "", "| seed | examples | rejected (no product op) | seconds | violations |",
            "| ---: | ---: | ---: | ---: | ---: |"]
    for s in r["per_seed"]:
        out.append(f"| {s['seed']} | {s['examples']} | {s.get('discarded', 0)} | {s['seconds']} | {s['violations']} |")
    return "\n".join(out) + "\n"
