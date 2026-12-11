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

## Review of #511 (R1-R3)

The fault used by the new tests is `git config status.showUntrackedFiles bogus`:
`git status` then fails while `reset`, `merge` and `rev-parse` still work. A
corrupt index was not enough, because git then refuses the reset too and the
destructive half could not be seen (measured in a scratch repo).

| finding | fix | test (each seen red first) |
| --- | --- | --- |
| R1 source: `porcelainStatus` / `hasWorktreeChanges` / `isDirty` / `changedPaths` read a failure as clean | they throw the checked `GitOps.Unreadable`; `headHashKnown` tells an unborn HEAD from an unreadable one | "R1: git status that fails is never 'clean' at the source" (also `setAside` refuses) |
| R1 `MonoRepoSync` reset over edits | reads HEAD and status first; on Unreadable, refuses before moving; the rollback's second status check fails closed | "R1: sync <repo> does not reset over an edit..." (red: the edit was destroyed) |
| R1 `UnitSupersession.blockedFrom` -> retirement | Unreadable blocks | "R1: a migration does not retire..." |
| R1 `ChildHomeMaterializer.checkoutIsModified` | Unreadable is modified | "R1: the materializer reads ... as modified" |
| R1 `MonoRepoCustody` syncOne / aheadOf / held count | unreadable HEAD refuses (not "up to date"); aheadOf says cannot say; the plan says status failed | "R1: home sync refuses (never 'up to date')..." |
| R2 per-worktree refs | `localTips` for a worktree adds `refs/worktree/*`, `refs/bisect/*` | "R2: a per-worktree ref ..." |
| R3 | `docs/mono-repo.md`: a worktree with no merge target is judged over the whole store | doc only |

Other callers moved to a decision by the checked exception: the overwrite gate
`DereferencedStoreLinks.worktreeChangesBeyond` (a failure is a change it cannot
exclude, so the sync refuses and names why), `isAuthoredDirty` (unreadable HEAD
= moved on), `UnitTrunkPull` (FAILED, nothing pulled), `ProjectLibResolver`
(refuses before its `reset --hard FETCH_HEAD`), `UnitPublisher` and
`MonoRepoPublisher` (refuse), `BuildRunner` run line (`dirty: "unknown: ..."`),
the MERGE_CONFLICT self-heal in `LiveInterpreter` (not cleared unless git
answers; `unmergedFilesIfKnown`).

### Every other GitOps method that maps a git failure to empty/false/null

| method | failure reads as | disposition |
| --- | --- | --- |
| `headHash` | null | reporting only now; deciders use `headHashKnown` (custody, MonoRepoSync, isDirty, isAuthoredDirty). 50 remaining callers record or print a commit |
| `porcelainStatusNoLock` | null | already "cannot say"; its callers check null |
| `changedPathsIfKnown`, `ignoredPaths`, `unpushedCommits`, `localTips`, `worktreeEntries`, `reachableNotFrom`, `notHeldBy`, `unmergedFilesIfKnown` | empty Optional | cannot say, by type |
| `isAncestor`, `hasCommit`, `containsAll` | false | the safe direction for every caller: "not contained" refuses |
| `publishedRefContaining` | null | the safe direction: "on no remote" refuses |
| `revList` | empty | in aheadOf falls back to naming HEAD (still blocks) |
| `commitsBetween` | -1 | documented "cannot say" |
| `unmergedFiles` | empty | guards before a merge (SyncGitPin, home sync) are followed by a status check that now refuses; the self-heal that clears a record uses the IfKnown form |
| `worktrees` | empty | release of a worktree throws on it ("does not name the clone"); RepoCommand / BuildRunner report |
| `hasStash` | false | `SubpathSync.putBack` stops dropping stashes of its own scratch mirror (not a user tree); `ReportUseCase` reports |
| `indexEntries`, `pathsOfCommit`, `refListing`, `blobText`, `cleanTree`, `cleanCommit`, `unitGitIdentity`, `refreshIndex` | empty/null | identity and reporting reads: a failure is "no clean identity" (re-digest / modified), not deletion |
| `currentBranch`, `originUrl`, `remoteUrl`, `remoteBranchHash`, `remoteDefaultBranch`, `detectInstallRef`, `repoRoot`, `pathInRepo` | null | naming and reporting; no deletion is decided on them |
| `isGitRepo`, `isAvailable`, `branchExists` | false | "not a repository" is decided first and custody's `unreadableCheckout` refuses a directory that is not one |
| `fetchAllRemotes`, `fetchRef`, `clone`, `checkoutDetached`, `switchToBranch`, `setOrigin`, `initLocalSnapshot`, `mergeAbort`, `resetHard`, `stashPop`, `commitAll`, `commitPaths`, `worktreeAddDetached`, `worktreeRemove`, `deleteMergedBranch`, `checkoutPaths` | false/null = "the action failed" | an action's own result, which each caller already treats as a failure |

### Validation after the review fixes

- `jbang RunTests.java`: ALL PASSED (MonoRepoCustodyKeepsGitWorkTest 15/15; the six new cases were 6 red before the fix).
- Graphs via the lock wrapper: mono-repo PASSED (20261211-002727), home-clone PASSED (20261211-003316), home-sync PASSED (20261211-003618), home-integrity PASSED.
- No graph node was added in this round; graph temp homes from it are left in `$TMPDIR` (`sm-testgraph-*`).
