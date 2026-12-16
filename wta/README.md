# wta — the worktree engine

`wta` is the one piece of code that adds, removes, moves, prunes and releases a
git checkout or worktree in a skill-manager home (epic monorepo-cache,
`definitions.worktree_engine`). It works over any git repository.

**wta does not judge whether work is saved** (MRC-49, design
`results/epic-monorepo-cache/design/announce-then-delete.md`, model
`specs/program_model/AnnounceThenDelete.tla`). It has no custody, no remote trust, no trash,
no journal and no adopt. A destructive verb ANNOUNCES exactly what it would delete and deletes
exactly that once the caller confirms the announcement. Whether that is safe is the reader's
call -- an agent reading git's own `status` and `log`, which the announcement carries.

## The verbs

```
uv run --project wta wta list        --store S
uv run --project wta wta add         (--store S | --store-root R --url U) --home-id H --path P [--from REF] [--home DIR]
uv run --project wta wta remove      (--checkout P | --store S (--worktree P | --home-id H)) [--yes --plan D]
uv run --project wta wta release     (--checkout P | --store S (--worktree P | --home-id H)) [--yes --plan D]
uv run --project wta wta close-out   --home DIR [--home-id H] [--check | --yes --plan D]
uv run --project wta wta close-out   --worktree P [--yes --plan D]
uv run --project wta wta prune       --store S [--gone P ...]
uv run --project wta wta move-detect --store S [--search DIR ...] [--repair]
uv run --project wta wta manifest    --root DIR [--out FILE]
```

- **One store per source repository.** `add` creates a bare store (`--store-root` + `--url`
  name it `<name>-<hash of url>.git`) and fetches into `refs/remotes/origin/*` only, so a
  fetch can never move a home's branch. The store is built in a private directory and renamed
  into place; a failed add removes only what it made (its branch, at the sha it made it at),
  never the store (G6).
- **Each home on its own branch.** A home's checkout is a worktree on
  `refs/heads/home/<home-id>/<branch>`; `add` never leaves it detached.
- **Every outcome is one JSON document** on stdout: `{"wta": 1, "verb", "outcome":
  "ok"|"announced"|"refused"|"error", "exit_code", "cases": [...], "result": {...}}`. The
  exit code is the outcome's (ok 0, announced 0, refused 20, error 21); a bad command line is
  `WTA-USAGE-INVALID`, a step that failed `WTA-STEP-FAILED`.

### Announce, then delete

remove, release and both close-outs run twice. Nothing prompts.

1. **Announce** (no `--yes`; `close-out --check` is the same): outcome `announced`, exit 0,
   nothing changed. `result` holds
   - `delete`: the exact deletion set -- `worktrees` (path, store, registration, `main`,
     state, lock reason), `branches` (store, ref, **sha**: the tip it will be deleted at,
     `with_store`), `stores`, `records`, `directories`;
   - `kept`: what the verb leaves and why (a branch another worktree has checked out, a home's
     namespace that `remove` keeps);
   - `warning`: the verbatim text below; `information`: `git status --short` and
     `git log --oneline @{u}..` for each worktree in the set, labelled as information;
   - `plan`: the digest of the deletion set; `confirm`: the command that deletes it;
     `text`: all of it for a person (also printed on stderr when stderr is a terminal).

   > This will permanently delete everything listed below. Nothing is kept and nothing can be
   > restored. Any work you have not committed and pushed, or saved elsewhere, will be lost.
   > wta does not check this for you.

2. **Act** (`--yes --plan <digest>`): takes every lock the set needs, recomputes the set and
   deletes exactly it -- or deletes nothing and answers `WTA-PLAN-CHANGED` with the new
   announcement in `result`. A bare `--yes` is `WTA-PLAN-REQUIRED`.

What the act guarantees (each is a test in `tests/test_guarantees.py` and a property in
`tests/properties/announce.py`):

| | guarantee | mechanism |
| --- | --- | --- |
| G1 | nothing is deleted that was not announced, branch tips included | plan digest; each branch deleted with `update-ref -d <ref> <announced sha>` (a moved branch is kept, `WTA-BRANCH-KEPT`); a store deleted only while its refs are exactly the announced ones |
| G2 | another home is never touched | plans are computed for the target home only (a record is the home its `home_id` names); a branch checked out elsewhere is announced as kept, and re-checked just before its delete; what is inside a deleted directory is listed by name (below) |
| G3 | a store is deleted only when no other home holds anything in it | the store step re-checks registrations, namespaces and records under the lock; `add` takes the same lock |
| G4 | two runs on one store do not interleave | the store lock (`<store>/wta.lock`, `WTA-STORE-BUSY`), held from recompute to the last step |
| G5 | a killed act is finished by running again | each step's effect re-discovers as an empty plan item: announce again and confirm |
| G6 | creating a store never removes one | temp directory + rename; only its own directory is discarded |

- **Never a guess about a missing directory.** git cannot tell a moved checkout from a
  deleted one: a missing registration is announced with state `missing`; addressed from where
  it now is, it is `WTA-WT-MOVED` (`move-detect --search`, `--repair`). No verb runs a
  store-wide `git worktree prune`; registrations it does not target are left and named
  (`WTA-PRUNE-SIBLING-KEPT`). `prune --gone P` forgets a registration the operator says is
  gone; it never deletes a branch.
- **List and delete: everything inside a deleted directory is named** (MRC-56, owner Q1 at
  step 2g; supersedes MRC-53's refusal). wta does not judge whose anything is. Every directory
  a verb would remove is walked whole -- into checkouts and homes, with no exemption (a
  worktree's own `<worktree>/.skill-manager` included), following no symlink -- and every git
  entry and home inside it is itemised in `result.inside` (and, one line each, in `notes`):
  a worktree's `.git` file (registered here, elsewhere, nowhere, or an orphan; its home by
  record or namespace; branch, tip, uncommitted/untracked counts, unpushed count), a
  repository, a bare repository or store (its refs, and every worktree OUTSIDE the directory
  that uses it and so loses its store), a submodule's gitlink, and every home (by
  skill-manager layout, by `home.runtime.json`, by the `.wta-home.json` marker `wta add
  --home` writes, creating the home directory when needed (MRC-58), or by a record naming it). Paths compare by file identity, never as text;
  there is no "copy" rule. The plan digest covers the listing, so any change inside is
  `WTA-PLAN-CHANGED`; each act step walks its directory again under the locks right before
  removing it and stops (`WTA-STEP-FAILED`, that directory kept) unless what is inside is
  exactly what was announced. The only refusal left is a directory that cannot be read
  (`WTA-DIR-UNREADABLE`): it cannot be listed. `WTA-HOME-NESTED` is retired.
- **A listed repository's state is git's own view plus every commit that exists only there**
  (MRC-58, owner Q1 at step 2h; no fingerprint of files).
  - **Commits only here.** Every git item in `result.inside` (worktree, repository, store,
    gitlink), every deleted worktree in `delete.worktrees`, and every deleted store in the new
    `result.store_states` carries `only_here_count` (exact), `only_here` (at most 100 shas, newest
    first) and `only_here_from` (the git dirs asked). They are the commits reachable from what the
    deletion removes -- any branch, tag, stash entry (stash@{n} too), reflog entry, HEAD or
    per-worktree ref (`refs/worktree/*`, `refs/bisect/*`), in the repository and in every
    submodule's git dir below it (`modules/**`, also `worktrees/<id>/modules/**`) -- and from no
    remote-tracking ref. For a worktree whose store stays, a commit still reachable from a ref the
    act keeps (or another worktree's HEAD) is not "only here". A worktree item inside a deleted
    directory whose store lies outside names none: its git data stays.
  - **Changes.** A git item's state, and each deleted worktree's (`tip`, `upstream`, `unpushed`,
    `changes`, `untracked`, `status`, `diff`), is `git status --porcelain=v2
    --untracked-files=all` (every untracked file on its own) plus `diff`, a hash of `git diff
    HEAD`. The digest covers all of it, and each act step compares it again: a second edit to a
    modified file, a new file in an untracked directory, a file written in the target worktree
    itself, or a new commit only here, is `WTA-PLAN-CHANGED` (or stops the act at that step).
  - **Not looked at:** files git ignores, and anything git does not report (the content of an
    untracked file). They are not named and a change to them is not PLAN-CHANGED. The warning says so.
  - **Refusals.** A `git status`, diff, ref or reflog read that fails refuses
    `WTA-DIR-UNREADABLE`, as does a directory inside a `.git`, a bare store or a deleted
    worktree's admin dir that cannot be read, and a path too long to read. Stores and repositories
    found inside a directory a worktree verb removes are locked through the act.
  - **One level up as one level down.** Removing a repository's main worktree lists the worktrees
    and homes that use it (`store_states[].users`, "loses its store") and goes on confirm;
    `WTA-STORE-HAS-DEPENDENTS` is retired. A `git clone --shared` borrower is out of scope.
- **Strict argv.** No option abbreviations (`--ye` is `WTA-USAGE-INVALID`, never `--yes`);
  `wta [<verb>] --help` answers one JSON document whose `result.help` is the text.
- **`close-out --worktree P`** is a ticket worktree's close-out (skt): the worktree, its
  branch when that branch is not in another home's namespace and nothing else has it out, and
  the owning home's record.

### Migrating a clone (no `adopt`)

A home that holds a full clone moves onto a store in three steps, each the operator's:

```
# 1. every branch of the clone into the home's namespace -- additive, never forced (no `+`)
git -C <store> fetch <old-clone> 'refs/heads/*:refs/heads/home/<home-id>/*'
# 2. a worktree on the home's branch, beside the clone
uv run --project wta wta add --store <store> --home-id <home-id> --path <new path>
# 3. announce the old clone's deletion, read it (status, unpushed log), then confirm it
uv run --project wta wta remove --checkout <old-clone>
uv run --project wta wta remove --checkout <old-clone> --yes --plan <digest>
```

Uncommitted files in the clone are the announcement's information: commit or copy them first.
`git worktree move <new path> <old path>` afterwards puts the worktree where the clone was.
`tests/test_engine.py::test_migration_fetch_the_clones_branches_add_then_announce_the_clones_deletion`
runs the sequence.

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

**Retired cases** (MRC-49). A case is never deleted: one the engine no longer meets carries
`retired: true`, stays in every generated file (the Java enum keeps the constant, `retired()`
says so; the docs list it under "Retired cases"), and the engine must never emit it --
`gen_catalog.py --check` fails when `src/wta/*.py` names one, and `Finding` raises on one.
The `outcomes:` section fixes the four outcomes and their exit codes.

## Tests

```
uv run --project wta pytest wta/tests -q
uv run --project wta pytest wta/tests -q -k 'announce or guarantee'     # the guarantees
WTA_PBT=announce uv run --project wta pytest wta/tests/properties/test_announce_properties.py -q -s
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
or error (MRC-49 adds `announced`; the clients accept it in MRC-50); `exit_code` is an integer, the one the outcome fixes and the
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
