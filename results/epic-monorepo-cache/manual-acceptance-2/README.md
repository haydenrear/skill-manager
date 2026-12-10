# Manual verification, second pass: epic monorepo-cache (#463)

A second operator-and-agent pass over the integrated epic, after MRC-21 fixed the
first pass's findings. It re-ran MAN-1..14, then went after the five areas the
attribution record names as the source of every data-loss defect: the store,
clone shapes, `cache apply`, mono-repo custody and sync/publish, and moon builds.
Nothing was fixed. No product code, test, graph or spec was changed.
Machine-readable rows are in [`findings.yaml`](findings.yaml).

**Result: 18 findings.** 4 data loss, 5 untrue records, 1 stranded work,
1 refuses a valid use, 5 confusing, 2 documentation. Three of the four data-loss
paths are in mono-repo custody (MRC-12); all three delete git commits that exist
nowhere else. One finding is a regression from an MRC-21 fix (MAN2-7).

## Summary

| id | area | severity | finding | introduced by |
| --- | --- | --- | --- | --- |
| MAN2-1 | custody, primary clone | data loss | removing the primary clone destroys a `git stash`: `--glob=refs/stash` matches nothing | MRC-12 |
| MAN2-2 | custody, private clone | data loss | a private-clone child is judged by HEAD only; another branch or a stash is deleted by `repo release` and passes `home close-out` | MRC-12 |
| MAN2-3 | custody, moved tier | data loss | the primary is removed while a moved child worktree still uses its object store; the child's commit is lost | MRC-12 |
| MAN2-4 | close-out / sweep | data loss | close-out says "holds nothing that removing it would destroy" over hand-edited cache trees; `skt ticket sweep --yes` deletes them | pre-epic; surfaced by MRC-11 |
| MAN2-5 | publish | refuses valid use | a publish whose change is one new file in a nested member dir fails "could not commit" | MRC-12 |
| MAN2-6 | names | stranded work | a unit installed alone under a member's name cannot be uninstalled, removed or synced | MRC-10 |
| MAN2-7 | describe vs apply | untrue record | `apply_needed` lists repos for a link with no parent; apply says the home already matches | **MRC-21** |
| MAN2-8 | skt status | untrue record | `applied <mode> (every class)` is computed from five classes; units and repos differ | MRC-11 (plugin) |
| MAN2-9 | skt status / publish | untrue record | the parent of any project-tier home is said to be the operator root, even when it was cloned from another home | pre-epic; surfaced by MRC-8 |
| MAN2-10 | store location | untrue record | after the store moves, `cache report` says every entry is gone while its store section lists them live | MRC-7 |
| MAN2-11 | apply, entry points | confusing | lazy -> none keeps a cold shim whose build is refused; link -> none removes it | MRC-11 |
| MAN2-12 | apply -> shared | confusing | the keep-private remedy does not rebuild; `build --force` in private mode overwrites the protected edit | MRC-11 |
| MAN2-13 | wording | doc | "builds on demand" remains in `cache apply` output and `home clone --help` | MRC-11; help pre-epic |
| MAN2-14 | sync | doc | `sync <repo>` merges a checkout with unpushed commits without `--merge` | MRC-12 |
| MAN2-15 | apply, npm | confusing | npm link -> private drops the mono-repo's moon runner | MRC-11 |
| MAN2-16 | derived data | untrue record | after `build --stale` installs moon, `skt status` still says "NOT provisioned" | MRC-14 |
| MAN2-17 | store integrity | confusing | a store entry edited by hand is materialized into new homes unchecked | MRC-7 |
| MAN2-18 | MAN-11 coverage | confusing | with user-scope agent variables, `sync` in a non-root home still writes skills and MCP entries to user scope | pre-epic; surfaced by MRC-21 |

## Regression check: MAN-1..14

| id | result | what was seen |
| --- | --- | --- |
| MAN-1 | fixed | a default clone makes the relative wrapper a cold shim; `build --stale` builds it |
| MAN-2 | fixed | an edited `bin/cli/m2s` is kept as `.m2s.kept-<digest>` on -> none |
| MAN-3 | changed | describe, report, record and `repo show` agree; skt's cache line still says "every class" over five classes (MAN2-8) |
| MAN-4 | fixed | case-1 resolve projects the member in the same run |
| MAN-5 | fixed | `cache set repos shared` + `cache apply` gives a link home a worktree |
| MAN-6 | fixed | clones to `.skill-manager-x` / `-y` verify |
| MAN-7 | fixed | the printed `home shims --home` works; `skt moon run cli:build` then runs |
| MAN-8 | fixed | parent moved: one apply reshapes pm first and converges |
| MAN-9 | fixed | one statement per repos row, `[cache.creation]` once |
| MAN-10 | fixed | the stray is named; 33 home files counted, not listed |
| MAN-11 | fixed in part | `refresh-plugins` refuses at user scope; `sync` still projects there (MAN2-18); DF-03 stands |
| MAN-12 | not re-run | deferred as DF-02 |
| MAN-13 | fixed | the doc now says `skill-project.toml` with `[project]` is required |
| MAN-14 | fixed | `skt ticket new --help` and the docs say nothing is built at creation |

## Findings

### Data loss

**MAN2-1 (MRC-12).** `GitOps.unpushedCommits` is documented as reading "any local
branch, HEAD or stash", and passes `--glob=refs/stash`. Without a wildcard, git
reads that as `refs/stash/*`, which matches nothing. A primary clone holding only
a stash was removed by `uninstall` (dry run "would remove"), and the stash commit
exists nowhere. A side branch in the same position was caught (b37df77 refused).
The fix is to pass `refs/stash` as a plain revision. A unit test that stashes
before asking would have caught it.

**MAN2-2 (MRC-12).** `MonoRepoCustody.aheadOf` compares the checkout's HEAD with
the merge target's HEAD. A private clone has its own object store, so its other
branches, tags and stash exist only there. Three cases:

- In `priv`, `repo release` deleted a clone holding a stash.
- After reinstalling, `repo release` deleted a clone holding commit 4a29b35 on
  branch `side`, with HEAD back on a clean `main`.
- In a three-tier chain, `home close-out` of `t3` (repos private) reported "✓
  holds nothing that removing it would destroy" while branch `side3` held a commit
  found only in t3.

When the merge target is missing, the same code falls back to `unpushedCommits`,
which does see the side branch. So the check is stricter with no parent than with
one.

**MAN2-3 (MRC-12).** `primaryRemovalRefusal` skips a registered worktree whose
directory is not at the recorded path. `unpushedCommits` does not read other
worktrees' HEADs. Sequence: child `r2c` (a worktree) made a commit, the child's
directory was moved, and `uninstall` in `root2` removed the primary. The moved
checkout is no longer a git repository and commit 2d138c7 is gone. The docs ask
for `repo release --all` before deleting a child, but a moved child is still in
use.

**MAN2-4 (pre-epic gate; surfaced by MRC-11).** Docs say close-out "reconciles
units only", but the verdict sentence is absolute. With `data.txt` edited in T-1's
skill-script tree and `semver/index.js` edited in its npm tree, `skt ticket sweep
--target main --yes` removed T-1 and both edits went with it. `cache apply` in the
same home refuses the same delete ("data.txt was changed after the install").
Sweep did refuse T-2 for a unit edit, and refused T-1 while it held uncommitted
git paths or unpushed commits.

### Untrue records

- **MAN2-7 is a regression from the MAN-5 fix.** `ReposShape.applyNeeded` counts a
  link that should be a checkout as applicable without checking that a parent
  exists. `cache describe` then says "run cache apply", and apply answers "already
  matches", in a loop.
- MAN2-8, MAN2-9 and MAN2-16 are in the plugin's `skt status`.
- MAN2-9 matters beyond display: `skt publish` syncs to "the parent above", which
  for t3 is the root, skipping t2. Without `SKT_ROOT_HOME`, a scratch home's
  parent printed as `~/.skill-manager`.
- MAN2-10: the home record pins the shared store's absolute path.

### Other

MAN2-5 is a git pathspec quirk. In the example repository,
`git add -A -- ':(top,literal)plugins/hello-mono-plugin/NEW.md' ':(top,exclude,glob)**/__pycache__/**'`
stages nothing. With a second changed path the commit succeeds and holds both,
which is how it first looked like a concurrency failure. The other findings are
described in `findings.yaml`.

## What passed

- **`cache apply`, every mode transition, both directions.** skill-script was
  walked private→shared→link→lazy→none→private→link→none→lazy→shared→private;
  uv-tools and npm through similar cycles. After every step, `describe` (mode,
  applied, observed, in_sync), `applied-shape.json` and the tools agreed, except
  MAN2-11.
- **Hand edits inside trees.** An added `site-packages` module, an edited npm file
  and an edited `data.txt` refused lazy, link and none, naming the path. `shared`
  kept the tree private. An edited entry point was kept aside.
- **Interrupts.** `cache apply` was SIGKILLed at 1–5 s (journal and `.reshape-aside`
  left); each rerun recovered and the tools ran.
- **Concurrent applies.** Two applies in one home serialize on the home lock.
- **Shared store.** Publish and materialize during a prune loop: `obtain` retries
  on a pruned entry, and the code was read for the race. `cache store prune`
  removed only unreferenced entries.
- **Three tiers.** root → t1 (full) → t2 (repos private, skill-script shared) →
  t3. Clones verified. The `home sync` chain t3→t2→t1 merged each step. Reverse
  unit sync held back a local edit. Close-out refused unmerged commits.
- **Mono-repo.**
  - `--direct` publish with the remote ahead placed the commit on the remote
    tip.
  - Uncommitted edits refuse `sync`.
  - A member renamed in its manifest arrived by `sync` as +new / −old, with the
    projection swapped.
  - Uninstalling from the root with 6 live worktrees was refused.
  - A link home's build was refused with a working remedy.
- **Moon.** A second worktree, with sources unchanged, got a cache hit with
  correct output after the first changed its sources.
- **skt.** `skt ticket new`, default and `--cache-profile cheap`. Sweep's dry run
  and `--yes` refused for git work and unit edits, removed only the gated home,
  and released its worktree from the primary clone.

## Not exercised

- **A real Claude Code or Codex session.**
- **GitHub, and `publish` opening a PR.** Every remote was a local bare repository.
- **The MAN-12 kill** (deferred).
- **`skt ticket close` on its own.** Its gate was exercised through `sweep` and
  `home close-out`.
- **Moon `--cache none`.** I did not find the spelling `skt moon` passes; the
  first pass covers it.
- **Moon store corruption: inconclusive.** One blob edited by hand did not change
  the restored output, and I did not establish which file the blob held.
- **A real prune/publish race.** Each JVM start took about 4 s, so only two prunes
  ran during the apply. Covered by reading the code only.
- **Two homes materializing one key at once.** The first pass covered this.
- **Cross-volume `link`/`shared`, Linux, disk-full, and permission failures.**
- **`skt publish`.** It was not run, because of MAN2-9's wrong-parent risk.
- **The plugin as published.** Installing it needs private repositories, so
  git-issue-workflow was installed from a copy with its `skill_references`
  emptied (import warnings for `tla-spec-dev` followed).

## Environment

| | |
| --- | --- |
| tested commit | skill-manager `8a29c9b3` on `epic/monorepo-cache` |
| plugin | tla-spec-dev-plugin `63c9f9a4` (fresh clone, `origin/epic/monorepo-cache`) |
| date | 2026-12-10 |
| tester | Claude Opus 5.5 (agent), driving the raw build (`skill-manager` wrapper → jbang) from a scratch clone of the epic tree |
| host | macOS 27.2.1, arm64, APFS; load average 7–18 (a full graph sweep ran concurrently) |
| java / jbang | Java 21 / jbang 0.137.0 |
| uv | host 0.13.7; bundled 0.4.18 |
| node | host 25.6.1; bundled 22.9.0 |
| moon | 2.6.8 (npm `@moonrepo/cli`) |
| git / python | 2.54.0 (Apple Git-157) / 3.14.6 |
| Claude Code CLI | 2.1.341 |

**Isolation.** Everything ran under one scratch directory: root homes, project and
worktree homes, local bare remotes, `SKILL_MANAGER_SHARED_STORE`, a gateway on its
own port, and `SKT_ROOT_HOME`. Agent directories defaulted to each home's parent,
with no agent variables exported. `GIT_CONFIG_GLOBAL` was a scratch file. The real
homes, agent directories and `~/Library/Caches/skill-manager` were not written.

**Side effects outside scratch:**

- install logs in the system temp directory;
- moon's own `~/.moon` and `~/.proto`;
- jbang, uv and npm download caches.

One read-only `skt status` ran before `SKT_ROOT_HOME` was set and read
`~/.skill-manager` (MAN2-9).

The scratch tree (3.6 GB apparent, mostly copy-on-write clones) was left in place.
