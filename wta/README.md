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
uv run --project wta wta prune       --trash (--store S | --root T) [--older-than DAYS] [--force]   (default 14)
uv run --project wta wta move-detect --store S [--search DIR ...] [--repair]
uv run --project wta wta close-out   --home DIR [--manifest M] [--home-id H] [--check [--offline] [--fast]]
uv run --project wta wta trash       list (--store S | --root T)
uv run --project wta wta trash       restore OP_ID (--store S | --root T)
uv run --project wta wta journal     --store S [--abandon | --resume]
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
- **Judge, then act on the same state** (MRC-45). wta's lock excludes other wta runs, not git
  or an editor. Every destructive act is compare-and-swap: a print of what the verb judges
  (every ref, HEAD, reflog and registration of the store; every file of each checkout or home
  it deletes, git dirs included) is taken before the judgement and again immediately before the
  act. Any difference refuses `WTA-CHANGED-DURING-OP` and deletes nothing; a ref is deleted only
  with its judged old value. close-out walks the home again under its locks.
- **Nothing is deleted outright: the trash** (MRC-45). remove, release, prune and close-out
  RENAME each directory they delete into `<trash-root>/<op-id>/items/` and move each ref to
  `refs/wta-trash/<op-id>/...`, with a `manifest.json`; the result carries
  `"trash": {"op_id", "root", "items"}`. The trash root is `<store-root>/trash` beside a bare
  store, `<git-dir>/wta/trash` in a non-bare one, and for close-out the first store outside the
  home (else `<home's parent>/.wta-trash`), or `--trash-root`. A rename that would cross devices
  refuses `WTA-TRASH-CROSS-DEVICE`: nothing is ever copied-then-deleted. Trash is never custody
  (`refs/wta-trash/*` are not roots) and never published. `wta trash restore <op-id>` puts every
  item back, or refuses `WTA-TRASH-RESTORE-BLOCKED` naming what occupies its place;
  `wta prune --trash --older-than <days>` is the only verb that deletes trash.
- **No self-confirming remote** (MRC-45). A remote whose URL (after `insteadOf`) resolves to a
  local path inside the store, a checkout of it, or anything the operation removes -- or whose
  git dir or alternates do -- confirms nothing. Remote names are passed after `--`.
- **Gitlinks and nested repositories are judged** (MRC-45). Every directory under a checkout
  that holds a `.git` -- at a gitlink path (`WTA-WT-SUBMODULE`) whether or not `.gitmodules`
  names it or it is initialised, or anywhere else (`WTA-WORK-NESTED-REPO`) -- refuses.
- **Nothing acts before the lock** (MRC-45). A store is built in a private directory whose lock
  this run holds, then renamed into place; a failed creation removes only its own directory.
  The journal records absolute paths and its directory; a journal with relative paths and no
  directory is never replayed; one whose replay finds nothing left (`WTA-NOT-INSTALLED`) is
  dropped; `wta journal --abandon` drops any other (kept in the trash). `wta list` shows it.
- **`close-out --check --offline`** (MRC-45, for `skt status`): no ls-remote, no fetch, no
  lock, nothing written; every commit local data does not prove held is at risk.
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
- **The trash is a judge** (MRC-47). `wta prune --trash` runs release's custody judgement on
  every entry it would delete -- commits reachable only from the entry's refs or directories
  (branches, detached HEADs, stashes, reflogs), uncommitted, untracked or ignored files in a
  trashed checkout, operator files in a trashed home -- against the surviving store and its
  remotes. An entry holding the only copy of anything is kept and named
  (`WTA-TRASH-HOLDS-WORK`); `--force` deletes it and lists what it dropped. `wta trash list`
  shows each entry's bytes and `holds_work`. One index per store root (`<trash root>/index.json`)
  names every other trash root an operation on that store used, so `--store S` sees them all
  and touches only S's entries. A bare store the engine did not make keeps its trash in its own
  git dir. `prune --trash` also sweeps a store creator's leftover `.<name>.wta-creating-<pid>-*`
  whose pid is gone.
- **Destructive acts are journaled before their first step** (MRC-47). remove, release, prune
  and close-out (its per-store steps AND its home move) write their plan into the trash entry
  and a journal in every store they touch -- close-out also into the home
  (`<home>/.wta-journal.json`) -- before acting. Every step is idempotent against its effect.
  A step that fails keeps the journal (`WTA-OP-STEP-FAILED` says how to go on): re-running the
  command (while its paths exist), `wta journal --store S --resume`, or any mutating verb on one
  of those stores FINISHES the plan; `wta journal --store S
  --abandon` ROLLS BACK the done steps from the trash. Before any of it, `check` tests what the
  steps need -- the trash root RESOLVED outside everything deleted, its device by `stat` on the
  resolved path, every directory renamable out of its parent -- and refuses
  `WTA-OP-PRECONDITION-FAILED` (or `WTA-TRASH-CROSS-DEVICE`), under `--check` too.
- **Publication trust** (MRC-47). A remote confirms a commit only when the URL git would use
  (`ls-remote --get-url`) names no local path, or one outside everything the operation judges;
  ssh/scp/file URLs naming this host are local. AND nothing replaces what answers for it:
  `remote.<n>.uploadpack`, `receivepack`, `vcs`, a `<transport>::` URL, or (for ssh)
  `core.sshCommand` / `GIT_SSH*`.
- **The print comes before the load** (MRC-47) in remove, release and prune, as in close-out.
- **`close-out --check --fast`** (MRC-47, for `skt status`): `--offline`, and the home's
  `cache/` is not walked; one `WTA-CACHE-NOT-JUDGED` line says so.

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
  exits 2 before wta starts, and skill-manager reports it as a client case
  with uv's own reason: `SKM-WTA-CRASHED: wta exited without its answer`,
  `detail: wta printed nothing on stdout (exit 2) ... -- stderr: error: No
  interpreter found for Python >=3.11 in managed installations ...`, and the
  case's remedy. Install a Python >= 3.11 (or reconnect) and re-run; nothing
  is left half-built.

An install with no `share/wta` (a pre-MRC-44 tarball) refuses with every probe
it tried: `no wta for home <home> -- tried: SKILL_MANAGER_WTA: unset; ...;
<prefix>/share/wta: no pyproject.toml`.

## Clients and their client cases

Two clients run wta: skill-manager's Java `WtaClient`
(`src/main/java/dev/skillmanager/wta/`) and the tla-spec-dev plugin's
`skt wta` / `skt status` (`skills/skt/src/skt/wta.py`). Neither re-implements
a check; both read wta's one JSON document. When wta gives **no outcome a
client can trust**, the client names one of the catalog's `client:` cases
(`SKM-WTA-*`, class `error`, exit 21; `docs/wta-cases.md`):

| id | when |
| --- | --- |
| `SKM-WTA-UNAVAILABLE` | no wta located for the home, or it would not start |
| `SKM-WTA-TIMEOUT` | the deadline passed -- for wta's exit or for reading its output; wta's whole process group was killed |
| `SKM-WTA-CRASHED` | wta exited non-zero with no JSON document |
| `SKM-WTA-NOT-JSON` | stdout is not exactly one JSON document (trailing data included), or (Java) it passed the 16 MiB cap |
| `SKM-WTA-DISAGREES` | the document is incomplete or contradicts itself or the catalog |
| `SKM-WTA-UNKNOWN-CASE` | a case id the client's catalog lacks (the engine is newer) |

**A complete document** (MRC-48). Both clients check every field before
trusting a document, and anything short of it is `SKM-WTA-DISAGREES`, never
ok: `wta` is the integer 1; `verb` is the verb run; `outcome` is ok, refused
or error; `exit_code` is an integer, the one the outcome fixes and the
process's own; `cases` is a list of objects each with an `id` and a `class`;
`result` is an object; no key appears twice. skt's `skt wta <verb>` applies
the same check as `skt status`, prints a complete document unchanged and exits
with its code; anything else is the client case on stderr, exit 21.

**Remedies.** Each client case's remedy is per client: the catalog's
`remedy: {java: ..., skt: ...}` (MRC-47). Java's names `SKILL_MANAGER_WTA`,
skt's names `SKT_WTA`; skt never prints the Java text.

**The overrides each client honours.**

| | Java `WtaClient` | skt |
| --- | --- | --- |
| which wta | `SKILL_MANAGER_WTA` (or `-Dskill-manager.wta`): a wta executable. **A release ignores it** unless the override's wta project has the bundled version and a byte-identical `src/wta/cases.py`, and says so (R2B-C7). | `SKT_WTA`: a wta project directory. Named and not a wta project: refused, never passed over. |
| else | `SKILL_MANAGER_INSTALL_DIR/wta` (every launcher exports it), run with `uv run --frozen --no-dev --quiet --project` | the home's pinned CLI (`<home>/bin/cli/skill-manager`, or `SKILL_MANAGER_CLI`): its `wta/`, or `<stage>/share/wta` for a release |
| no fallback | no working-directory probe | no `PATH` probe |
| environment | the bundled engine runs with every inherited `PYTHON*`, `VIRTUAL_ENV` and `UV_*` cleared except `UV_CACHE_DIR`, `UV_PYTHON_INSTALL_DIR`, `UV_PYTHON_DOWNLOADS`, `UV_OFFLINE` (R2B-C6); `UV_PROJECT_ENVIRONMENT=<home>/cache/wta/<version>/venv` | wta runs on skt's interpreter with `src/` on `PYTHONPATH` (or `uv run --project` if it ever has dependencies) |
| time | 10 minutes per call by default; one deadline covers the exit and both pipes, then the process group is killed | `skt status`: one budget for every call, 8 s, `SKT_STATUS_WTA_BUDGET=<seconds>` (finite, > 0, else a usage error, exit 2); `SKT_STATUS_WTA=off` skips the probe. `skt wta <verb>` waits for wta. |
