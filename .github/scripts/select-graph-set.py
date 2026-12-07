#!/usr/bin/env python3
"""Decide which test graphs this CI run executes, and say what it left out.

Why this exists
---------------
``ci.yml`` used to carry a hand-written matrix of twelve graph names. The
repository declares twenty-seven. Nothing reconciled the two lists, so the
fifteen that were never in the matrix were not *excluded* — they were simply
absent, and absence leaves no record. When the whole matrix was then gated
behind ``vars.ENABLE_TEST_GRAPH`` (#113) the same failure mode ran to
completion: CI executed zero graphs and reported success.

So the graph set is computed, not typed:

* ``ALL``      — every ``testGraph("...")`` registered in
                 ``test_graph/build.gradle.kts``. Read from the build file, so
                 a graph added there cannot silently miss CI.
* ``CORE``     — the subset that runs on every push and pull request.
* ``EXCLUDED`` — graphs deliberately kept out of *every* automatic set, each
                 with a reason and an issue number, printed on every run.
* ``FULL``     — ``ALL - EXCLUDED``. Runs on ``workflow_dispatch``
                 (``graph_set: full``). The 07:00 UTC ``schedule`` that also
                 ran it was removed at the owner's request (#461).
* ``TOUCHED``  — the graphs in ``FULL`` whose node sources a pull request
                 edits, followed through jbang ``//SOURCES`` (#461). Runs on
                 ``pull_request``, so a graph cannot rot unseen while its own
                 code changes.

Every name in ``CORE`` and ``EXCLUDED`` must exist in ``ALL`` or this script
exits non-zero. A graph renamed in the build file breaks the selector loudly
instead of quietly shrinking the matrix.

Outputs (GITHUB_OUTPUT, all JSON-safe):
    scope         core | full
    graphs        JSON array of graph names for the matrix
    count         number of graphs in that array
    deferred      JSON array of graphs in ALL but not in the selected set
    gateway_graphs JSON array of selected graphs that boot virtual-mcp-gateway

Usage:
    select-graph-set.py [--scope core|full] [--repo-root DIR] [--print]
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path

# ---------------------------------------------------------------------------
# CORE — runs on every push and pull request.
#
# Chosen for what the artifact-DAG epic (#100) actually changes: home
# provisioning, cloning, child homes, ticket worktree lifecycle, plugin
# registration. 8 graphs / 152 nodes, against 26 graphs / 326 nodes for the
# full set. The switch-off comment ("the graph matrix consumes too many
# hosted-runner resources") was true, and hosted minutes scale with the number
# of graphs, not with max-parallel — so the honest lever is the size of this
# list, and it is smaller than the twelve-graph matrix it replaces.
# ---------------------------------------------------------------------------
CORE: list[str] = [
    "smoke",               # 43 nodes — install/bind/sync/gateway spine; no docker since HP-11
    "home-clone",          # 13 — home cloning, the epic's subject
    "home-sync",           # 18 — sync up a tier
    "checkout-home",       # 7  — per-checkout home bootstrap
    "project-child-home",  # 12 — child homes
    "ticket-lifecycle",    # 13 — wt/skt ticket new + close
    "plugin-smoke",        # 21 — plugin layout + harness registration; no docker since HP-11
    "onboard",             # 9  — onboarding a unit end to end; no docker since HP-11
    "home-integrity",      # 12 — what a healthy home IS (#124); no docker, no postgres
]

# ---------------------------------------------------------------------------
# artifact-dag is DELIBERATELY NOT IN CORE YET, and not in EXCLUDED either.
#
# #114 asked for it in the CI subset. It is registered in build.gradle.kts and
# it runs — in the nightly `full` set, which is every registered graph bar the
# named exclusions. That is the middle option and it is the right one here.
#
# WHY NOT CORE. Three of its assertions state outcomes ARTI-07 (#108) and
# ARTI-08 (#109) owe and have not yet shipped: a `home verify` that treats
# declared-not-built as normal, a cold-artifact refusal that names its build
# command, and an uninstall that prunes the cache tree it provisioned. Those
# assertions ARE those tickets' acceptance criteria and must not be dropped —
# a graph without them would report the tickets done. But putting five known
# red assertions on every push and every PR spends the one signal core exists
# to give. This branch's own sibling ticket (#124) argued exactly that in
# DeclaredCliIsAttributed's class comment — "a permanently red core graph is a
# signal nobody reads within a week" — and it would be inconsistent to argue it
# there and not here. The wave ordering (#114 is wave 6, those are wave 5) says
# this graph should be green by the time it lands; that is a prediction, and
# core is not the place to bet on one.
#
# WHY NOT EXCLUDED. Exclusion removes a graph from `full` as well, and there is
# nothing wrong with this graph — its reds are true statements about the
# product. It should keep running nightly where the reds are visible and cost
# nobody a push.
#
# TO PROMOTE IT: once #108 and #109 are merged, add "artifact-dag" to CORE
# above with a node count. That is the whole change, and the graph going green
# is the evidence those tickets landed.
# ---------------------------------------------------------------------------

# ---------------------------------------------------------------------------
# mono-repo (MRC-10, #473) is NOT IN CORE and not in EXCLUDED: it is in `full`
# and in the local run set. It needs nothing a runner lacks (local bare git
# repositories, scratch homes, no docker, no network). It is out of CORE
# because its author wrote it and did not run it (the monorepo-cache epic runs
# only touched graphs per ticket, and MRC-10's validation was the unit suite).
# TO PROMOTE IT: after its first green reading on the epic tip, add
# "mono-repo" to CORE with a node count.
# ---------------------------------------------------------------------------

# ---------------------------------------------------------------------------
# sync-settles is NOT IN CORE either, and for a DIFFERENT reason than
# artifact-dag's. It is green.
#
# It pins the single biggest change-management drag the home mechanism has
# produced: two units in the operator's project home sat permanently
# unsyncable for nine days, first as MERGE_CONFLICT and then as "commits ahead
# of the installed baseline", with neither printed remedy able to clear either
# state. Every agent in every worktree cloned from that home inherited both.
#
# WHY NOT CORE. The node asserts the right property -- a sync must not strand
# the installed baseline behind a merge it already committed -- and passes. But
# it passes on a ROOT-TIER install/sync fixture, and the measured failure was
# on a PROJECT-TIER materialized child copy. Two candidate reproductions were
# tried and ruled out by measurement (see the node's class comment). So the
# node is unproven against the defect it is named for, and a graph that passes
# for the wrong reason is worth less in core than nothing: it would report the
# drag covered.
#
# TO PROMOTE IT: HIS-4 (#216) owns reproducing the project-tier case. Once the
# node is red against it and green after the fix, fold it into "home-integrity"
# and delete this graph -- the node carries its own fixture and shares no
# state, so the move is a file rename and a line here.
# ---------------------------------------------------------------------------

# ---------------------------------------------------------------------------
# EXCLUDED — kept out of core AND full, on purpose, with the reason visible.
#
# A quarantined test nobody can see is worse than a red one, so these are
# printed into the job summary of every run rather than living in a comment.
# ---------------------------------------------------------------------------
EXCLUDED: dict[str, str] = {
    "hyper-experiments": (
        "skill-manager#143 — reaches github, npm and the live RunPod API; none "
        "of the three answer a question about skill-manager. Already opt-in at "
        "the build level (HYPER_EXPERIMENTS=1 / HYPER_LOCAL_DIR), so it is not "
        "in validationRunAll either. Run it deliberately, not on a push."
    ),
    "cheap-checks": (
        "skill-manager#414 — a local verdict graph: its timing nodes need macOS "
        "`/usr/bin/time -l` and a checkout project home (<repo>/.skill-manager), "
        "and every CI job runs on ubuntu-latest without one. Run it on a "
        "developer machine: `python3 test_graph/run-graphs.py --only cheap-checks`."
    ),
    "session-hooks": (
        "skill-manager#467 — the instrument of GOAL-one-hook-per-session (epic "
        "#463): it runs the tla-spec-dev plugin's real hook scripts and skt "
        "source from the checkout project home (<repo>/.skill-manager), which no "
        "CI runner has, and it is red by design until the plugin's hook change "
        "and MRC-4 are both in that home. Run it on a developer machine: "
        "`python3 test_graph/run-graphs.py --only session-hooks`."
    ),
}

# session-hooks is EXCLUDED for the cheap-checks reason and the honest-pins one
# together: it reads the plugin from the checkout project home (LOCAL-ONLY), and
# it is the monorepo-cache epic's baseline harness, asserting the target, so its
# first reading is red (results/epic-monorepo-cache/baseline/). MRC-15 (#478)
# decides the goal from it; whether it then leaves EXCLUDED is that ticket's.

# cheap-checks is EXCLUDED because it is LOCAL-ONLY (owner decision on
# DEF-CC6-003, CC-8 #453), not because it is red: CC-6 (#443) read it green on
# the integrated epic tip. CheapChecksKit.timed runs BSD `/usr/bin/time -l` and
# projectHome() is the checkout's .skill-manager, so on an ubuntu runner it
# could only go red for environmental reasons. Excluded here means out of every
# CI set; run-graphs.py classifies it OPT-IN and still runs it with --only.

# sponsored was DELETED at HP-11 (#426), not excluded: it tested nothing but
# the registry server's sponsored-search feature, and skill-manager is not used
# through that server (owner: "we literally never use the server - ever"). At
# the same ticket smoke, onboard and plugin-smoke stopped booting docker,
# Postgres and the registry (PostgresUp/RegistryUp/CiLoggedIn/JwtValid).
#
# browser-auth, password-reset and refresh-flow were DELETED at HP-12 (#427)
# with the registry server itself: all three drove its OAuth/account surface
# through Selenium, so there is nothing left for them to test, and the
# test-graph-browser CI job went with them. refresh-flow's EXCLUDED entry
# (integration-repo #53) went too. hyper-experiments was CONVERTED, not
# deleted: it installs from a git/file coordinate now, and stays EXCLUDED for
# its third-party reach (#143).

# honest-pins was REMOVED from EXCLUDED at HP-9 (#413). It was opt-in while it was the
# honest-pins epic's baseline harness (one node per planted pin/record shape,
# red by design until fixed). The terminal evaluation read it fully green on
# the integrated epic tip -- sweep 20261107-212708, all 10 shape nodes passed,
# every control arm detected (results/epic-honest-pins/goals/) -- so it now
# runs in `full` (nightly and on dispatch) like any other graph. Not added to
# CORE: that is a separate decision, and core does not run on push/PR today.
# Its nodes are independent; locally, TESTGRAPH_CONTINUE_AFTER_FAILURE=1 keeps
# one red shape from skipping the rest.

# Deliberately not line-anchored: `hyper-experiments` is registered as
# `} else testGraph("hyper-experiments") {`, and a graph that is conditionally
# registered still has to be visible to this script so its exclusion can be
# stated rather than inferred from its absence.
_TESTGRAPH_RE = re.compile(r'(?<![\w.])testGraph\("([^"]+)"\)')
_TESTGRAPH_OPEN_RE = re.compile(r'(?<![\w.])testGraph\("([^"]+)"\)\s*\{')
_NODE_RE = re.compile(r'node\("([^"]+)"\)')

# A graph "declares a gateway node" if any node source name mentions Gateway:
# `common/GatewayPythonVenvReady.java`, `smoke/GatewayUp.java`,
# `onboard/OnboardGatewayHealthy.java`. A substring rather than a fixed list, so
# a gateway node added later is picked up without a second hand-kept list going
# stale — the failure mode this whole script exists to remove.
#
# THIS IS REPORTING, NOT A CONDITION, and the difference cost a commit to learn.
# The venv resolves a dependency from a PRIVATE repository, so the obvious move
# was to skip building it for graphs declaring no gateway node. That is wrong:
# `InstallCommand` runs `EnsureGateway`, which shells out to its own `uv sync`,
# so a graph with no gateway node still needs the venv the moment it installs
# anything — measured on run 31900307288, where `checkout-home` (no gateway node
# among its seven) died in `EnsureGateway`. `ci.yml` therefore builds the venv
# unconditionally. This list only says which graphs boot a gateway *explicitly*.
_GATEWAY_MARKER = "Gateway"


def _graph_nodes(repo_root: Path) -> dict[str, list[str]]:
    """Map each registered graph to the node sources it declares.

    A brace-depth walk rather than a parser: the build file is Kotlin DSL and
    each `testGraph("name") { ... }` block is balanced, which is enough.
    """
    build_file = repo_root / "test_graph" / "build.gradle.kts"
    if not build_file.is_file():
        sys.exit(f"select-graph-set: no build file at {build_file}")
    out: dict[str, list[str]] = {}
    current: str | None = None
    depth = 0
    nodes: list[str] = []
    for line in build_file.read_text(encoding="utf-8").splitlines():
        if current is None:
            m = _TESTGRAPH_OPEN_RE.search(line)
            if m:
                current = m.group(1)
                # Count braces from the match onwards, not over the whole line.
                # `hyper-experiments` is registered as
                # `} else testGraph("hyper-experiments") {`, and counting the
                # whole line let that leading `}` cancel the block's own `{`:
                # depth 0 on the first line, so the block closed immediately and
                # the graph was recorded with ZERO nodes instead of its 24. Not
                # cosmetic — this node list is what `gateway_graphs()` reads, so
                # the graph was reported as booting no gateway when it boots one.
                tail = line[m.start():]
                depth = tail.count("{") - tail.count("}")
                nodes = []
            continue
        nodes.extend(_NODE_RE.findall(line))
        depth += line.count("{") - line.count("}")
        if depth <= 0:
            out.setdefault(current, nodes)
            current = None
    return out


def _without_comments(text: str) -> str:
    """Blank out `//` and `/* */` comments, preserving offsets and line count.

    Discovery used to read the raw file, so a graph name written inside a
    comment registered a PHANTOM graph: the matrix would carry a name no
    Gradle task answers to, and the job for it fails on something that is only
    prose. Measured on 2026-09-19, when a rewritten header comment in
    build.gradle.kts took the registered count from 30 to 31 without a single
    graph being added. Comments in that file discuss `testGraph` constantly —
    that is the point of them — so discovery has to be able to tell the
    difference.
    """
    out = list(text)
    i, n = 0, len(text)
    state = None  # None | "line" | "block" | "string"
    while i < n:
        ch = text[i]
        if state is None:
            if text.startswith("//", i):
                state = "line"; out[i] = out[i + 1] = " "; i += 2; continue
            if text.startswith("/*", i):
                state = "block"; out[i] = out[i + 1] = " "; i += 2; continue
            if ch == '"':
                state = "string"
            i += 1
        elif state == "line":
            if ch == "\n":
                state = None
            else:
                out[i] = " "
            i += 1
        elif state == "block":
            if text.startswith("*/", i):
                out[i] = out[i + 1] = " "; state = None; i += 2; continue
            if ch != "\n":
                out[i] = " "
            i += 1
        else:  # inside a string literal
            if ch == "\\":
                i += 2; continue
            if ch == '"':
                state = None
            i += 1
    return "".join(out)


def discover_all(repo_root: Path) -> list[str]:
    build_file = repo_root / "test_graph" / "build.gradle.kts"
    if not build_file.is_file():
        sys.exit(f"select-graph-set: no build file at {build_file}")
    names = _TESTGRAPH_RE.findall(_without_comments(build_file.read_text(encoding="utf-8")))
    if not names:
        sys.exit(f"select-graph-set: no testGraph(...) registrations in {build_file}")
    # Preserve declaration order, drop duplicates.
    seen: dict[str, None] = {}
    for n in names:
        seen.setdefault(n, None)
    return list(seen)


def gateway_graphs(repo_root: Path, selected: list[str]) -> list[str]:
    nodes = _graph_nodes(repo_root)
    return [
        g for g in selected
        if any(_GATEWAY_MARKER in n for n in nodes.get(g, []))
    ]


_SOURCES_RE = re.compile(r"^//SOURCES\s+(.+)$", re.MULTILINE)


def _source_closure(repo_root: Path, node_paths: list[str]) -> set[str]:
    """Every repo-relative file a graph's nodes compile from.

    The node files named in the graph's `testGraph` block, plus everything
    reachable through jbang `//SOURCES` lines (support kits, `../lib/SmEnv.java`
    and the like), followed transitively and with globs expanded. Paths that
    leave the repository or do not exist -- the SDK, which `test_graph/sdk`
    symlinks into the gitignored project home -- simply contribute nothing:
    a PR cannot change them.
    """
    tg = repo_root / "test_graph"
    seen: set[Path] = set()
    todo = [tg / p for p in node_paths]
    while todo:
        f = todo.pop()
        if f in seen or not f.is_file():
            continue
        seen.add(f)
        for spec in _SOURCES_RE.findall(f.read_text(encoding="utf-8", errors="replace")):
            for token in spec.split():
                todo.extend(f.parent.glob(token) if any(c in token for c in "*?[") else [f.parent / token])
    out: set[str] = set()
    for f in seen:
        rel = os.path.relpath(os.path.normpath(f), repo_root)
        if not rel.startswith(".."):
            out.add(rel.replace(os.sep, "/"))
    return out


def touched(repo_root: Path, candidates: list[str], changed: set[str]) -> list[str]:
    """Graphs in `candidates` whose source closure intersects `changed`.

    A graph rots unseen when the code it is made of changes and nothing runs
    it (#461). Touching a file EVERY graph compiles (EnvPrepared, SmEnv)
    therefore selects every graph, which is the honest answer, not a cost to
    trim.
    """
    nodes = _graph_nodes(repo_root)
    return [g for g in candidates if _source_closure(repo_root, nodes.get(g, [])) & changed]


def select(scope: str, all_graphs: list[str],
           changed: set[str] | None = None,
           repo_root: Path | None = None) -> tuple[list[str], list[str]]:
    known = set(all_graphs)

    unknown_core = [g for g in CORE if g not in known]
    if unknown_core:
        sys.exit(
            "select-graph-set: CORE names not registered in build.gradle.kts: "
            f"{unknown_core}. A graph was renamed or removed; fix this list "
            "rather than letting the matrix shrink silently."
        )
    unknown_excluded = [g for g in EXCLUDED if g not in known]
    if unknown_excluded:
        sys.exit(
            "select-graph-set: EXCLUDED names not registered in "
            f"build.gradle.kts: {unknown_excluded}. Drop the stale exclusion."
        )

    if scope == "core":
        selected = list(CORE)
    elif scope == "full":
        selected = [
            g for g in all_graphs
            if g not in EXCLUDED
        ]
    elif scope == "touched":
        if changed is None or repo_root is None:
            sys.exit("select-graph-set: --scope touched needs --changed-files")
        selected = touched(repo_root, [g for g in all_graphs if g not in EXCLUDED], changed)
    else:
        sys.exit(f"select-graph-set: unknown scope {scope!r}")

    deferred = [g for g in all_graphs if g not in selected]
    return selected, deferred


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--scope", default=os.environ.get("GRAPH_SCOPE", "core"))
    ap.add_argument("--repo-root", default=os.environ.get("GITHUB_WORKSPACE", "."))
    ap.add_argument("--changed-files", default=os.environ.get("CHANGED_FILES"),
                    help="file listing repo-relative changed paths, one per line (scope touched)")
    ap.add_argument("--print", action="store_true", help="human-readable dump only")
    args = ap.parse_args()

    repo_root = Path(args.repo_root).resolve()
    all_graphs = discover_all(repo_root)
    changed = None
    if args.changed_files:
        changed = {
            ln.strip() for ln in Path(args.changed_files).read_text(encoding="utf-8").splitlines()
            if ln.strip()
        }
    selected, deferred = select(args.scope, all_graphs, changed, repo_root)
    needs_gateway = gateway_graphs(repo_root, selected)

    lines = [
        f"scope: **{args.scope}**",
        "",
        f"- registered in `test_graph/build.gradle.kts`: **{len(all_graphs)}**",
        f"- selected for this run: **{len(selected)}** — "
        + (", ".join(f"`{g}`" for g in selected) or "none"),
    ]
    if args.scope == "touched":
        lines.append(
            f"- `touched`: the graphs whose node sources (followed through "
            f"`//SOURCES`) this change edits; {len(changed or ())} changed file(s) "
            "examined. No graph touched means no graph job — run "
            "`python3 test_graph/run-graphs.py --only <graph>` locally, or "
            "dispatch with `graph_set: full`."
        )
    if deferred:
        lines.append(
            f"- not in this run ({len(deferred)}): "
            + ", ".join(f"`{g}`" for g in deferred)
        )
    lines.append("")
    lines.append("Deliberate exclusions (every scope):")
    for name, reason in EXCLUDED.items():
        lines.append(f"- `{name}` — {reason}")
    lines.append("")
    lines.append(
        "**Every selected graph needs the virtual-mcp-gateway venv, and "
        "therefore the PRIVATE `haydenrear/tracing_skill` dependency** — "
        "`skill-manager install` runs `EnsureGateway`, which builds it. "
        + (
            "Booting a gateway explicitly: "
            + ", ".join(f"`{g}`" for g in needs_gateway)
            + f" ({len(needs_gateway)} of {len(selected)}); the rest reach it "
            "through `install`."
            if needs_gateway
            else "No selected graph boots a gateway explicitly; they reach it "
            "through `install`."
        )
    )
    summary = "\n".join(lines)

    print(summary)

    if args.print:
        return 0

    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a", encoding="utf-8") as fh:
            fh.write(f"scope={args.scope}\n")
            fh.write(f"graphs={json.dumps(selected)}\n")
            fh.write(f"count={len(selected)}\n")
            fh.write(f"deferred={json.dumps(deferred)}\n")
            fh.write(f"registered={len(all_graphs)}\n")
            fh.write(f"gateway_graphs={json.dumps(needs_gateway)}\n")

    step_summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if step_summary:
        with open(step_summary, "a", encoding="utf-8") as fh:
            fh.write("## test-graph selection\n\n" + summary + "\n")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
