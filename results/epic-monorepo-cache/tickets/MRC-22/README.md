# MRC-22 (#507): mono-repo custody keeps git work that exists nowhere else

Epic #463, branch `feature/mrc-22-custody` into `epic/monorepo-cache`.

## Items

| item | reproduced first | fix | pinned by |
| --- | --- | --- | --- |
| 0. tracked absolute symlinks + copied docker config under `specs/evals/harness/.evalhome/` | lint red against the previous index (5 links, 6 files) | `git rm` of the links themselves (targets never followed or read); `specs/evals/harness/.gitignore` already ignores `.evalhome*/` | `TrackedSymlinksStayInsideTest` (absolute or escaping target; anything tracked in `.evalhome*/`) |
| 1. MAN2-1 stash lost with the primary | yes, red | `GitOps.unpushedCommits` asks `GitOps.localTips` (branches, tags, `refs/stash` and every stash reflog entry, HEAD + HEAD reflog, every registered worktree's HEAD) against `--remotes`; `--glob=refs/stash` matched nothing | `MonoRepoCustodyKeepsGitWorkTest` "MAN2-1: ..." (uninstall + dry run refuse, stash kept; control: no stash, removed) and "MAN2-1 at the git layer" (`stash@{1}` named and counted) |
| 2. MAN2-2 private clone judged by HEAD only | yes, red (stash, side branch, three-tier close-out, worktree reflog-only commit) | `MonoRepoCustody.stranded` + `Custody.stranded`: every other local name (clone: whole store; worktree: HEAD reflog) whose commit neither `--remotes` nor the parent checkout (its branches, tags, remote refs, HEAD) holds blocks close-out and release; in `--json` as `stranded` | four MAN2-2 cases in `MonoRepoCustodyKeepsGitWorkTest` (each with a control that clears it: push, merge into parent); graph node `mono.repo.private.clone.keeps.git.work` |
| 3. MAN2-3 primary removed under a moved worktree | yes, red | `primaryRemovalRefusal` reads `GitOps.worktreeEntries` (present or not); a missing worktree refuses with `worktree repair` / `worktree prune`; alternates users among known homes refuse | "MAN2-3: ..." (moved home still reads its commit afterwards). Alternates outside known homes: deferred MRC-22-DF-01 |
| 4. review #498-1 declared cache dir at any depth | yes, red | declared `[[cache.dir]]` matches at its path only | "#498-1: ..." (`services/cache/` is custody, `cache/blob` is not) |
| 5. review #498-2 failed `git status` reads clean | yes, red | `changedPathsIfKnown`, `ignoredPaths`, `unpushedCommits`, `localTips`, `worktreeEntries` return empty Optional when git fails; custody sets `unreadable` ("git could not answer ...") and refuses, `--force` included; the `--force` worktree re-check and the home-sync merge guard no longer read a failure as clean | "#498-2: ..." (worktree and primary, corrupt index, under `--force`). Publisher's `changedPaths`: deferred MRC-22-DF-02 (not a deletion path) |

## Data-loss checklist (every mono-repo path that deletes)

| deletion | proof that precedes it | test where the proof fails and nothing is deleted |
| --- | --- | --- |
| `release` WORKTREE: `git worktree remove` | `releaseRefusal` -> `inspect` (dirty, ahead of parent, stranded HEAD reflog, authored ignored, unreadable / git cannot answer); `--force` retry only when status and ignored are both answered and empty | reflog-only commit case; #498-2 case; MRC-17 ignored-file case |
| `release` WORKTREE: `git branch -d` | git's own merged check (`-d`, never `-D`) | git refuses an unmerged branch (no skill-manager test) |
| `release` CLONE: recursive delete | `releaseRefusal` (above, whole store) + `unreadableCheckout` at the point of deletion | MAN2-2 stash and side-branch cases; three-tier close-out |
| `release` PRIMARY: recursive delete | `primaryRemovalRefusal`: every registered worktree, linkers, alternates users, status, ignored, unpushed over every local name, each "cannot say" a refusal | MAN2-1, MAN2-3, #498-2 primary half |
| install rollback (`MonoRepoInstaller.undoPlacement`) | deletes only a primary this install placed moments ago; otherwise `release` | unchanged (MRC-17) |
| `CacheReshaper.provisionCheckout` rollback | only what this step placed, while records still say link | unchanged |

## Validation

- Unit: `jbang RunTests.java` ALL PASSED (2090 cases), the new suite included.
- Model: `scripts/model_currency.py --check`: (c) 0 of 30 families, 0 of 96 paths uncatalogued. No model change.
- Graphs, local, via the host lock wrapper (verdicts from each sweep ledger):

  | graph | run | verdict |
  | --- | --- | --- |
  | mono-repo (with the new node) | 20261210-233934 | PASSED |
  | mono-repo, fix OFF (GitOps, MonoRepoCustody, HomeCommand at 35f1acb2) | 20261210-235838 | FAILED: only `mono.repo.private.clone.keeps.git.work`, 5 of 6 assertions red (release deleted the clone with the stash) |
  | home-clone | 20261210-234307 | PASSED |
  | home-integrity | 20261210-234522 | PASSED |
  | agentic-cache (6 GB volume) | 20261211-000123 | PASSED |

- CI on PR #511, run 48669838492: unit job, test-graph mono-repo and doc-smoke
  green. The first run (48668485177) failed the unit job on a Maven Central
  read (`Could not read artifact descriptor for org.slf4j:slf4j-api`) and the
  new node on MRC-22-DF-03. "Lint release signal for rebase merge" is red by
  the `MRC-22:` commit-subject rule, as on earlier MRC ticket PRs.

## Found here

- MRC-22-DF-03: `home clone --cache repos=private` fails its own
  verification (derived data `cache/mono-repos/<repo>.json` names the source
  home), on ubuntu CI and on macOS. Deferred; the new node reads the clone and
  its records instead of that exit code.

## Graph temp homes left (not deleted)

`$TMPDIR/sm-testgraph-4100656465513853703`, `sm-testgraph-mono-10586621640002952747`,
`sm-testgraph-2260061649246335774`, `sm-testgraph-8015465372284740286`,
`sm-testgraph-11463257362198829219`, `sm-testgraph-mono-2274758624785365851`,
`sm-testgraph-13943720998764294075` (its project and worktree homes were on the
released agentic-cache volume).
