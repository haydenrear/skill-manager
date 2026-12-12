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
- **Read whole, judge, then act.** A mutating verb reads every registration of the store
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
- **The stash is store-wide** (git keeps one `refs/stash` per repository). Removing a
  worktree keeps it; only deleting the store can drop it, and then it refuses
  `WTA-WORK-STASH`.
- **Regenerable means proven.** Only a file a manifest (`wta manifest`, written by whoever
  generated the files) lists with the same digest is regenerable; `close-out` reads the whole
  home and refuses any other file (`WTA-HOME-OPERATOR-FILE`, `WTA-HOME-TREE-EDITED`).
- **Interrupted operations** leave `<store>/wta/journal.json`; the next mutating verb on that
  store re-runs it first (judged again from scratch) and reports `WTA-OP-INTERRUPTED`.

Tests: `wta/tests/test_engine.py` (each verb and case on real git in a temp dir); the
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
