# wta — the worktree engine

`wta` is the one piece of code that adds, removes, moves, prunes, adopts and
releases a git checkout or worktree in a skill-manager home (epic
monorepo-cache, `definitions.worktree_engine`). It works over any git
repository. No skill-manager caller uses it yet (MRC-34..37 migrate them).

## The engine (MRC-30)

```
uv run --project wta wta list        --store S
uv run --project wta wta add         (--store S | --store-root R --url U) --home-id H --path P [--from REF]
uv run --project wta wta remove      (--checkout P | --store S (--worktree P | --home-id H)) [--gone] [--manifest M]
uv run --project wta wta release     (--checkout P | --store S (--worktree P | --home-id H)) [--gone] [--manifest M]
uv run --project wta wta prune       --store S [--gone P ...]
uv run --project wta wta move-detect --store S [--search DIR ...] [--repair]
uv run --project wta wta close-out   --home DIR [--manifest M] [--home-id H] [--check]
uv run --project wta wta manifest    --root DIR [--out FILE]
uv run --project wta wta adopt       DIR (--store S | --store-root R [--url U]) --home-id H [--home DIR]
                                     [--record F | --source U --commit C] [--branch main]
```

- **One store per source repository.** `add` creates a bare store (`--store-root` + `--url`
  name it `<name>-<hash of url>.git`) and fetches into `refs/remotes/origin/*` only, so a
  fetch can never move a home's branch.
- **Each home on its own branch.** A home's checkout is a worktree on
  `refs/heads/home/<home-id>/<branch>`; `add` never leaves it detached.
- **Every outcome is one JSON document** on stdout: `{"wta": 1, "verb", "outcome":
  "ok"|"refused"|"error", "exit_code", "cases": [{"id", "class", "severity", "title",
  "subject", "detail", "remedy"}], "result": {...}}`. The exit code is the case class's
  (0, 20 refused, 21 error); a bad command line is `WTA-USAGE-INVALID`, an engine fault
  `WTA-OP-STEP-FAILED`.
- **Lock, then read whole, judge, then act.** A mutating verb takes the store's lock
  (`<store>/wta.lock`; another holder is `WTA-STORE-BUSY`) before it reads anything, and holds
  it through the act (MRC-42); `close-out` locks every store a checkout in the home belongs
  to. It reads every registration of the store
  (present, moved or missing: a registration's HEAD and reflog live in the store), every ref
  from its file (an unreadable one is named, `WTA-REF-UNREADABLE`), every reflog and the
  store-wide stash, then computes what the operation would drop. Nothing changes unless
  nothing named or held (MRC-27's NoSilentLoss) would be lost and no working tree it deletes
  holds an edit, an untracked or unproven ignored file, a nested repository, a submodule, a
  hidden index-flagged change or an in-progress git operation.
- **Never a guess about a missing directory.** git cannot tell a moved checkout from a
  deleted one, and neither can the engine: a targeted missing registration is
  `WTA-WT-MISSING` until the operator says `--gone` (and even then its HEAD is judged), or
  `move-detect --search` finds the directory pointing back (`WTA-WT-MOVED`, `--repair`).
  No verb runs a store-wide `git worktree prune`; registrations it does not target are
  left and named (`WTA-PRUNE-SIBLING-KEPT`).
- **Published means a remote says so now** (MRC-42). A commit counts as published only when
  it is reachable from a tip some configured remote advertises to `git ls-remote` at decision
  time (a tip the store lacks is fetched as objects only, no ref changes). `refs/remotes/*`
  are the store's own files -- anyone can `git update-ref` one, and a fetch can be old -- so
  they are judged like any other ref the operation drops (`WTA-WORK-UNPUSHED-BRANCH`). The
  remotes are asked only when something would otherwise be lost; a remote that does not
  answer confirms nothing. Every git call runs with `GIT_NO_REPLACE_OBJECTS=1` and without
  any caller `GIT_*` variable that relocates objects, refs, namespaces or config.
- **close-out judges every git dir in the home** (MRC-42). A worktree moved into the home is
  `WTA-WT-MOVED`; any other checkout no registration is at (a `--separate-git-dir` clone, a
  copy of a live worktree) is `WTA-WT-UNACCOUNTED`. Nothing unjudged is deleted.
- **The stash is store-wide** (git keeps one `refs/stash` per repository). Removing a
  worktree keeps it; only deleting the store can drop it, and then it refuses
  `WTA-WORK-STASH`.
- **Regenerable means proven.** Only a file a manifest (`wta manifest`, written by whoever
  generated the files) lists with the same digest is regenerable; `close-out` reads the whole
  home and refuses any other file (`WTA-HOME-OPERATOR-FILE`, `WTA-HOME-TREE-EDITED`).
- **Interrupted operations** leave `<store>/wta/journal.json`; the next mutating verb on that
  store re-runs it first (judged again from scratch) and reports `WTA-OP-INTERRUPTED`.

## Adopt (MRC-31)

`wta adopt <dir>` turns a directory into a worktree of the store AT THE SAME PATH
(`wta/src/wta/adopt.py`):

- **A full clone** (`<dir>/.git` is a directory; WTA-ADOPT-FULL-CLONE). Every object the clone
  reaches from a ref, HEAD, a reflog entry or its index is copied into the store first; then
  every branch is named `refs/heads/home/<home-id>/<branch>`, tags stay tags (one the store holds
  differently becomes `refs/tags/home/<home-id>/<tag>`), any other ref the store does not already
  reach, and the tips of commits only a reflog holds, are named under
  `refs/heads/home/<home-id>/wta-adopted/`, the stash entries are appended to the store's one
  stash, and the reflogs are copied beside their refs. Only once every root of the clone is
  proven named in the store is the registration built (HEAD, index, HEAD reflog, per-worktree
  refs, sparse-checkout, config.worktree) and `<dir>/.git` swapped for a `.git` file. The working
  tree is never touched: staged, edited, untracked, ignored files and nested repositories stay
  as they were. The old git dir is kept at `<store>/wta/adopted/<home-id>-<stamp>.gitdir`
  (config, hooks, info); only its objects are dropped, after the proof.
- **A copied unit** (no `.git`; WTA-ADOPT-COPIED-UNIT) with provenance (`--record` an installed
  JSON with `origin` + `gitHash`, or `--source` + `--commit`): a worktree on
  `refs/heads/home/<home-id>/<branch>` at that commit whose index is the commit and whose files
  are the directory's, so every difference shows as a change. An orphaned `.git` file is
  recovered the same way.
- **A worktree of the store** (`.git` file): already adopted (finished, if an adopt stopped), or
  moved (`git worktree repair`, the model's `WtaAdopt`).

It refuses, changing nothing, on: another repository's clone or provenance
(WTA-ADOPT-REMOTE-MISMATCH), a clone with worktrees of its own (WTA-STORE-HAS-DEPENDENTS),
absorbed submodule git dirs, alternates, an incomplete shallow history, the store's own
checkout or a copy of a live worktree (WTA-ADOPT-CANNOT-CARRY), an in-progress git operation,
a git lock, an unreadable ref or reflog, no provenance (WTA-ADOPT-NO-PROVENANCE), a commit the
remote does not have (WTA-ADOPT-COMMIT-UNKNOWN), or a home id already holding a checkout in
the store (WTA-WT-BRANCH-CHECKED-OUT). A failed step rolls back what adopt wrote; an
interrupted adopt leaves the journal, and the next run (of adopt, or any mutating verb on the
store) resumes from the step it reached.

Tests: `wta/tests/test_adopt.py`; `wta/tests/test_engine.py` (each verb and case on real git in a temp dir); the
property harness drives the engine through `tests/properties/adapters/wta_engine.py`.

## The case catalog

`catalog/cases.yaml` is the one source of every case the engine can meet.
Everything else is generated from it:

| generated file | for |
| --- | --- |
| `src/wta/cases.py` | the engine (Python enum `WtaCase`) |
| `../src/main/java/dev/skillmanager/wta/WtaCase.java` | skill-manager (Java enum `WtaCase`) |
| `../docs/wta-cases.md` | agents: id, meaning, remedy |

Adding a case is one YAML entry and a regeneration:

```
uv run --project wta python wta/tools/gen_catalog.py          # rewrite the three files
uv run --project wta python wta/tools/gen_catalog.py --check  # fail when any is stale
```

`catalog/coverage.md` maps every finding the catalog was seeded from to a case,
or says why it is not a worktree case.

## Tests

```
uv run --project wta pytest wta/tests -q
```

## Shipped with skill-manager (MRC-44)

A release tarball (and so a brew install, which unpacks it under `libexec/`)
carries this project at `share/wta/` — `pyproject.toml`, `uv.lock`, `README.md`
and `src/`; `tests/` and `tools/` are development-only and not shipped. The one
staging recipe is `.github/scripts/stage-release-tarball.sh`, which
`release.yml` runs to publish and `ci.yml`'s `release-tarball-smoke` job runs,
unpacks and exercises on every PR (`.github/scripts/release-tarball-smoke.sh`;
run it locally the same way).

**Version.** wta is pinned to skill-manager's version: release-please bumps
`wta/pyproject.toml` and the `wta` entry of `wta/uv.lock` with
`SkillManagerCli.RELEASE` (`release-please-config.json` `extra-files`).
`WtaClientTest` fails when the two differ, and the staging script refuses to
build a tarball whose wta says another version.

**How it runs.** The launcher exports `SKILL_MANAGER_INSTALL_DIR=<prefix>/share`;
`WtaClient` finds `share/wta` there and runs

```
uv run --frozen --no-dev --quiet --project <prefix>/share/wta wta <verb> ...
```

with the home's uv (bundled under `<home>/pm`, else `PATH`; brew depends on
`uv`) and `UV_PROJECT_ENVIRONMENT=<home>/cache/wta/<version>/venv`. Nothing is
written under `share/` — the smoke runs it against a read-only prefix.
`skill-manager wta <args>` (hidden) runs exactly that and prints the document,
naming on stderr which probe answered.

**The first wta call on a fresh install** creates that venv. Dependencies
resolve with uv at first run; nothing is vendored, because there is nothing to
vendor: wta has no runtime dependencies (`dependencies = []`; `--no-dev` skips
the test group), and uv builds the project itself with its built-in `uv_build`
backend, so the build fetches nothing. What it does need is a Python >= 3.11:

- a system or uv-managed Python >= 3.11 is found → the venv is built offline in
  well under a second, and later calls reuse it;
- none is found and the network is up → uv downloads a managed CPython once
  (into uv's own Python directory, shared by every home), then builds the venv;
- none is found and there is no network (or `UV_PYTHON_DOWNLOADS=never`) → uv
  exits 2 before wta starts, and skill-manager reports it with uv's own reason:
  `wta: could not run: wta printed nothing on stdout (exit 2) ... -- stderr:
  error: No interpreter found for Python >=3.11 in managed installations / hint:
  A managed Python download is available for Python >=3.11, but uv is set to
  offline mode`. Install a Python >= 3.11 (or reconnect) and re-run; nothing is
  left half-built.

An install with no `share/wta` (a pre-MRC-44 tarball) refuses with every probe
it tried: `no wta for home <home> -- tried: SKILL_MANAGER_WTA: unset; ...;
<prefix>/share/wta: no pyproject.toml`.
