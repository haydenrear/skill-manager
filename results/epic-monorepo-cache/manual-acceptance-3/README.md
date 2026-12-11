# Manual verification, third pass: epic monorepo-cache (#463), fixes MRC-21..25

A targeted operator-and-agent pass over what MRC-21..25 changed. It re-ran every
reproduction the first two passes marked fixed, then went at each fix where it
is new: custody under broken git (MRC-22), close-out and plugin enablement
(MRC-23), records after moves (MRC-24), names and pinned/subpath sync (MRC-25),
and the link-to-checkout move (MRC-21). Nothing was fixed. No product code,
test, graph or spec was changed. Machine-readable rows are in
[`findings.yaml`](findings.yaml).

**Result: 17 findings.** 6 data loss, 5 untrue records, 1 refuses a valid use,
4 confusing, 1 documentation, 0 stranded work. Three of the data-loss paths are
in mono-repo custody, which MRC-22 set out to close; each gets round it by a
door it did not check (a ref git skips with a warning, a sibling's `git worktree
prune`, a record that cannot be parsed). Two findings are regressions introduced
by fix code: MAN3-13 (MRC-21's kept-aside entry point fails `home verify` for
good) and MAN3-11 (MRC-23's recorded prior writes a codex line the operator
never wrote). Three more are fixes that cover one path and miss a sibling one
(MAN3-7, MAN3-9, MAN3-12).

## Summary

| id | area | severity | finding | introduced by | regression from MRC-21..25 |
| --- | --- | --- | --- | --- | --- |
| MAN3-1 | custody, broken ref | data loss | a loose ref git cannot read is skipped by `for-each-ref` (exit 0, a warning); `uninstall` removed the primary and the only copy of a branch's commit, and a private clone's `repo release` / `home close-out` pass | MRC-22 (895c1055, `localTips`) | no: a gap in the MRC-22 fix |
| MAN3-2 | custody, sibling release | data loss | `repo release` of any worktree home runs `git worktree prune`, which forgets a moved sibling worktree; the MAN2-3 refusal then no longer fires and `uninstall` deletes the moved home's commit | MRC-12 (9f8a4ad6, `GitOps.worktreeRemove`) | no: MRC-22 missed it |
| MAN3-3 | custody, corrupt record | data loss | with `installed/<repo>.json` unparsable, `home close-out` says "holds nothing that removing it would destroy" over a private clone holding an unpushed commit; `list`, `repo list`, `uninstall` say nothing is installed | pre-epic read-as-absent; MRC-25 R2 (f334a25e) fixed install only | no: incomplete fix |
| MAN3-4 | sync baseline / pin | data loss | a plain `sync <unit>` that answers "already current" records the local HEAD (with an unpushed authored commit) as the baseline; the next `sync <unit> --to <sha>` discards the commit | pre-epic (7e399678 up-to-date refresh; 6c129d5c pin) | no; worse than MRC-25-DF-03 records |
| MAN3-5 | close-out scope | data loss | an operator's own `bin/cli/mytool` and `NOTES.md` in a ticket home: close-out green, `skt ticket sweep --yes` deletes them | pre-epic gate; MRC-23 scope | no |
| MAN3-6 | custody, branch reflog | data loss (low) | a commit held only by a non-HEAD branch reflog (`side2@{1}`) is not counted; the primary would be removed | MRC-22 (895c1055) scope | no |
| MAN3-7 | plugin enablement | untrue record | #481-1 is fixed for `plugins/<name>` only: a mono-repo member whose `plugin.json` cannot be read is pruned (`claude`/`codex` uninstall run) and its enablements released, exit 0 | MRC-23 (980ccbcd, `stillInstalled`) | no: incomplete fix |
| MAN3-8 | mono-repo uninstall | untrue record | after `uninstall <repo>` the marketplace still lists the member plugin (a dangling link) and codex keeps the home's own `enabled = true` and the root's `false` until `refresh-plugins`; only claude's release is printed | not bisected (mono-repo uninstall path, MRC-12) | not established |
| MAN3-9 | cache report | untrue record | link home, parent moved: `cache report` marks repos "<- run cache apply"; `describe` says nothing to apply and `apply` says "already matches" | MRC-11 (ceb8921a); MRC-24 fixed describe only | no: MAN2-7 residue |
| MAN3-10 | skt status | untrue record | the same home: skt says "description and applied shape DIFFER for npm, pm, skill-script, tools, uv-tools: run cache apply"; they agree, and apply changes nothing | plugin MRC-11 (f979942d) | no |
| MAN3-11 | codex release | untrue record (low) | a codex table the operator wrote with no `enabled` key is recorded with prior `true`; the release writes `enabled = true` into it | MRC-23 (eb7b835a, prior values) | **yes** |
| MAN3-12 | names | refuses valid use | a refused subpath sync prints `sync hello-mono-plugin --merge`, the ambiguous bare name; following it is refused, `./hello-mono-plugin` works | MRC-24 (`./<unit>`), remedies not updated | no: incomplete fix |
| MAN3-13 | `home verify` | confusing | after `-> none` keeps an edited entry point aside, `home verify` fails on `.m2s.kept-*` for good; its remedy `build --stale` is refused (class none) | **MRC-21** (ce82e564, keep-aside) | **yes** |
| MAN3-14 | custody remedy | confusing | a commit held only by HEAD's reflog blocks close-out; the remedy names `git branch -D` / `tag -d` / `stash drop`, none of which clears it | MRC-22 (895c1055) | no |
| MAN3-15 | `repo show` | confusing | an unreadable HEAD prints `commit - (detached)` instead of "cannot say" | MRC-12 era `RepoCommand` | no |
| MAN3-16 | MAN2-18 guard | confusing | `install` in a non-root home with user-scope agent variables prints three `✗ agents:` lines and exits 0; `sync` exits 1 for the same | MRC-23 (980ccbcd) | no |
| MAN3-17 | wording | doc | the cold shim's header still says "generated for a home that builds artifacts on demand" | pre-epic (5662d49b) | no: MAN2-13 residue |

## Regression check

| id | result | what was seen |
| --- | --- | --- |
| MAN-1 | fixed | a default clone makes `m2s` a cold shim; `build --stale` builds it and it runs |
| MAN-2 | fixed | an edited `bin/cli/m2s` is kept as `.m2s.kept-<digest>` on `-> none` (but see MAN3-13) |
| MAN-3 | fixed | worktree child: describe, report, record and `repo show` all say repos shared |
| MAN-4 | fixed | case-1 `project resolve` projects `hello-mono-skill` in the same run |
| MAN-5 | fixed | link home, `cache set repos shared` + `cache apply` gives worktrees (two repositories) |
| MAN-6 | fixed | clone to `<root>/.skill-manager-x` verifies |
| MAN-7 | fixed | the printed `home shims --home` works; `skt moon run cli:build` then runs |
| MAN-8 | fixed | parent moved: one apply converged every class |
| MAN-9 | fixed | the repos row is one statement |
| MAN-10 | fixed | case-1 publish dry run lists the one member path only |
| MAN-11 | fixed in part | `refresh-plugins` refuses at user scope (exit 1); entries already there are not removed (DF-03) |
| MAN-12 | not re-run | deferred (MRC-21-DF-02) |
| MAN-13 | fixed | the doc requires `skill-project.toml` with `[project]` |
| MAN-14 | fixed | the docs and the plugin say nothing is built at creation |
| MAN2-1 | fixed | one, two and a dropped-middle stash each refuse the primary's removal |
| MAN2-2 | fixed | private clone: stash and side branch refuse `repo release` and close-out |
| MAN2-3 | changed | a direct `uninstall` refuses and names `worktree repair` / `prune`; a sibling's `repo release` prunes the moved worktree and the refusal is gone (MAN3-2) |
| MAN2-4 | fixed | skill-script (added file), uv-tools, npm and entry-point edits refuse close-out and sweep |
| MAN2-5 | not re-run | deferred (MRC-24-DF-01) |
| MAN2-6 | fixed | `./hello-mono-plugin` reaches the standalone unit (but see MAN3-12) |
| MAN2-7 | changed | `describe` fixed; `cache report` and `skt status` still say run cache apply (MAN3-9, MAN3-10) |
| MAN2-8 | fixed | skt names the seven classes |
| MAN2-9 | fixed | skt reads the parent from the descent record |
| MAN2-10 | fixed | after the store moves, report and store summary agree; prune keeps every entry |
| MAN2-11, 12, 14, 15, 17 | not re-run | deferred (MRC-24-DF-02..05, 07) |
| MAN2-13 | changed | `home clone --help` fixed; the cold-shim header still says "on demand" (MAN3-17) |
| MAN2-16 | fixed | skt says "moon 2.6.8 provisioned" after `build --stale` (product half deferred, DF-06) |
| MAN2-18 | fixed | `sync` refuses (exit 1), nothing under the user scope; `install` exits 0 (MAN3-16) |

## Findings

### Data loss

**MAN3-1.** MRC-22's custody reads every local name with `git for-each-ref`.
When a loose ref cannot be read (`chmod 000 .git/refs/heads/side3`, or a ref
file holding garbage), git prints `warning: ignoring broken ref` and exits 0, so
the ref is not there for custody and nothing is "cannot say". The doc promises
the opposite: "one git cannot answer about ... 'cannot say' refuses, it never
reads as 'nothing there'". `uninstall hello-mono-repo --yes` in home c1 removed
the primary, and commit `22e20c78` exists nowhere. In a private clone (p2)
`repo release --dry-run` said "would remove" and `home close-out` was green over
the same fault. An index the tests corrupt is caught. A ref is not, because the
MRC-22 fault injection used only `status.showUntrackedFiles bogus` and a corrupt
index. The fix would read `for-each-ref`'s stderr, or check it with `git
show-ref --verify` / `fsck --no-dangling`.

**MAN3-2.** `GitOps.worktreeRemove` runs `git worktree prune` after every
`git worktree remove`. Prune drops every registered worktree whose directory is
not where git recorded it, and that includes a moved home. MRC-22's MAN2-3 fix
rests on that registration. Sequence: two worktree homes w4 and w5 of c2. w5
commits `6f9b1935`, and its directory is moved. `uninstall` in c2 refuses, as
fixed. Then `repo release` in w4 (an unrelated home) succeeds and prunes w5's
entry. The moved checkout is now "not a git repository", the next `uninstall`
in c2 is a dry-run "would remove", and the real run deleted the primary and the
commit. The same prune also dropped a deleted home's registration, which was
the only thing naming that home's commit. The docs list prune as part of
releasing a worktree. The custody rule says prune is the operator's call "only
if it is gone for good".

**MAN3-3.** MRC-25 R2 made an unparsable `installed/<name>.json` refuse an
install. Every other reader still takes it for absent (`read()` unchanged, as
MRC-25 says). Truncate a private-clone child's record to 40 bytes while its
clone holds an unpushed commit `3a09c893`. `home close-out --home p3 --into c3`
exits 0: "✓ ... holds nothing that removing it would destroy" (with the record
intact it refuses, naming 3a09c89). In e3 the same state gives `list` with no
mono-repo rows, `repo list` "(no mono-repos installed ...)", and `uninstall
hello-mono-repo` "unit not found". A sweep would delete the clone.

**MAN3-4.** Home e5: install m2-tools at B (record `gitHash` = B). Commit L5 in
`skills/m2-tools` and do not push it. `sync m2-tools --to A` refuses, correctly
("HEAD carries commits past the installed baseline"). Now run a plain `sync
m2-tools`. It prints "1 already current", and the dirty-but-up-to-date branch
of `SyncGitHandler` calls `refreshSourceRecord`, which records HEAD = L5 as the
baseline. `sync m2-tools --to A` then says "moved 5813515aa7 → pin 18550ab07e".
L5 is on no branch, only in the reflog. MRC-25-DF-03 records the same discard
as "reachable only from a record that already lacks a gitHash". It is reachable
from an ordinary record by one plain sync. (DF-03's own path was also
reproduced as recorded, and that sync printed "1 merged" while merging
nothing.)

**MAN3-5.** MRC-23 holds trees and their entry points to proof. A file an
operator adds anywhere else in a ticket home (`bin/cli/mytool`, `NOTES.md`) is
not read. Close-out still says "holds nothing that removing it would destroy",
and `skt ticket sweep --target main --yes` removed T-1 with both files. The docs
scope close-out to units, trees and mono-repos; the verdict sentence is
absolute.

**MAN3-6.** `localTips` reads HEAD's reflog and the stash's, not other branches'.
A commit left only in `side2@{1}` (the branch was reset) is not counted, and the
primary's removal is a dry-run "would remove". This is low risk (git keeps such
reflog entries for 30 days by default), but the doc lists a "HEAD or HEAD's
reflog" commit as protected, and an operator who reset a branch has the same
expectation.

### Untrue records

- **MAN3-7.** `PluginEnablements.stillInstalled` checks `plugins/<name>`. A
  member plugin lives under `repos/<repo>/plugins/`. `chmod 000` its
  `plugin.json` and run `home refresh-plugins`: "could not read installed plugin
  ..." and then "pruned claude:/codex:" and "released" for both agents, exit 0.
  The control, a standalone plugin, keeps both entries and says "its enablement
  is kept, not pruned".
- **MAN3-8.** Uninstalling a mono-repo regenerates the marketplace before its
  checkout goes. `marketplace.json` keeps `hello-mono-plugin` (a link into the
  removed checkout), and `.codex/config.toml` keeps
  `hello-mono-plugin@skill-manager-<id>` `enabled = true` and the root's
  `false`. The overrides record still names the codex key. A later
  `refresh-plugins` prunes and releases them. Uninstalling a standalone plugin
  does all of this at once.
- **MAN3-9 / MAN3-10.** Cheap home c8, parent p8 moved, one apply converged:
  `cache describe` apply_needed `[]`; `cache apply` "already matches". Yet
  `cache report` prints `repos private link ... <- run cache apply`, and `skt
  status` says the description and applied shape DIFFER for five classes and
  names `cache apply`. skt computes "declared" from the profile name (cheap =
  link) and does not apply the no-parent fallback the product does. skt also
  says the home "syncs back to" a parent path that no longer exists.
- **MAN3-11.** An operator table `[plugins."hello-mono-plugin@skill-manager"]`
  with only `note = "operator line"` is recorded with prior `"true"`. The
  release writes `enabled = true` into it, and the blank line before the next
  table is lost. The operator's line and comment survive (DF-10 holds).

### Other

- **MAN3-12.** The refused subpath sync's printed remedy is the ambiguous
  `sync hello-mono-plugin --merge`, which is refused. `sync ./hello-mono-plugin
  --merge` kept `work.md` and the edit and brought the upstream file (MRC-25
  item 5 holds). It exited 11 with "unit root is not installed", and the
  marketplace entry moved from the standalone plugin to the member.
- **MAN3-13.** After `cache apply` to none, `home verify` fails on
  `bin/cli/.m2s.kept-81ec752dcd22 -> .../cache/skill-script-m2-tools-m2s/venv/bin/m2s`
  ("provisioning was never completed"). The remedy, `build --stale`, is refused
  ("leaves skill-script out"), and verify stays red.
- **MAN3-14, 15, 16, 17.** These are in `findings.yaml`.

## What passed

- **Custody, primary clone (MRC-22).** Each of these refused `uninstall`, dry
  run and real: two stashes; one stash after dropping `stash@{0}`; tag only;
  HEAD-reflog only; detached HEAD commit; `refs/notes/commits`; a custom
  `refs/backup/x`; a corrupt index (also under `--force`, which is not an
  option of `uninstall`); `chmod 000 HEAD` ("not a readable git repository");
  a moved worktree and a deleted worktree ("worktree repair" / "prune" named,
  commit hashes listed). The controls passed: no stash, and an expired reflog,
  each said "would remove".
- **Custody, children.** A private clone with a stash refused `repo release`
  and close-out, and a garbage-content ref restored to valid refused again. A
  worktree with `refs/worktree/keep`, a HEAD-reflog-only commit, or an
  unreadable per-worktree HEAD refused release and close-out, and the primary's
  `uninstall` refused while that worktree existed. A moved worktree home was
  merged back with the printed `home sync`, and after `worktree repair` it
  released cleanly.
- **`home sync` under a failing `git status`.** It refused ("nothing shows it
  holds no held-back work"), and the parent's uncommitted edit was untouched.
- **Sweep.** `--yes` skipped a ticket for an edited npm tree, and for a corrupt
  index in its mono-repo worktree. The dry run says that it does not run the
  gate.
- **Close-out trees (MRC-23).** An uv-tools file edit, an npm edit, an added
  skill-script file, an edited entry point, an unreadable tree file and an
  unreadable `tree-records` directory each refused, naming the path.
- **Plugin enablement (MRC-23).** An operator's `true` was disabled and then
  restored on release. An operator's `false` for another key was kept. A
  `settings.json` that is a symlink stayed a symlink, written through to its
  0600 target, which kept 0600. A 0600 `config.toml` kept 0600. The operator's
  comment, `model` line and table line survived the codex release.
- **MAN2-18 (MRC-23).** `sync` in a non-root home with `CLAUDE_CONFIG_DIR`,
  `CODEX_HOME` and `GEMINI_HOME` at a fake user scope refused for all three
  agents, and nothing was written under the fake user scope by `sync`,
  `install` or `refresh-plugins`.
- **Records after moves (MRC-24).** Store moved: report, describe, apply dry
  run, `home verify` and `cache store prune --dry-run` agree. With an empty
  store re-created at the old path, the configured store is still read. Parent
  moved: one apply converged, and describe, the record and `repo show` agree.
- **Names (MRC-25).** Installing a skill named `hello-mono-repo` over the
  installed mono-repo was refused, the record unchanged. Over a truncated
  record it was refused, "cannot be read".
- **Valid use.** An unborn-HEAD project (`git init`, no commit) resolved as
  case 1, projected its member, and `repo show` said `commit - (branch main)`.
  Fresh installs, clones and clean checkouts worked throughout.
- **MRC-21.** Two link-held repositories, one parent's HEAD unreadable: the
  apply gave the first a worktree and failed the second, naming git's error.
  The records said `mixed`, describe said `apply_needed [repos]`, and the
  linkers note named only the still-linked one. After the fault was cleared, a
  rerun converged to shared.
- **Moon.** After `home shims`, `skt moon run cli:build` ran in a worktree
  home.

## Not exercised

- **A failed clone leaving no registered link (MRC-21, MAN-6 second half).**
  Two attempts to make `home clone` fail verification (a unit file and a
  symlink naming the source home) did not fail it, and no third was made. The
  registration was read only after clones that succeeded.
- **Alternates** (`git clone --reference` of a primary). Deferred,
  MRC-22-DF-01.
- **`pm` and `tools` tree edits at close-out.** Deferred, MRC-23-DF-01.
- **The harness uninstall failure (#481-5).** The real `claude`/`codex` CLIs
  answered every call, and no failing CLI was staged.
- **Cross-volume stores, Linux, disk-full, a real Claude or Codex session,
  GitHub and pull requests.** Every remote was a local bare repository.
- **The deferred rows.** MAN-12, MAN2-5, 11, 12, 14, 15 and 17 were not re-run.
- **`skt ticket close` on its own, and `skt publish`.**
- **The plugin as published.** `git-issue-workflow` and `skt` were installed
  from copies of the fresh clone, with `skill_references` and `skill-imports`
  emptied (they name private repositories).

## Environment

| | |
| --- | --- |
| tested commit | skill-manager `30c00a84` on `epic/monorepo-cache` (scratch clone, raw `./skill-manager` build via jbang) |
| plugin | tla-spec-dev-plugin `9d523995` (fresh clone, `origin/epic/monorepo-cache`) |
| date | 2026-12-10 |
| tester | Claude Opus 5.5 (agent), as operator and agent |
| host | macOS 27.2.1, arm64, APFS; a full graph sweep ran concurrently |
| java / jbang | Java 21 / jbang 0.137.0 |
| git / node / uv | 2.54.0 (Apple Git-157) / 25.6.1 / 0.13.7 |
| moon | 2.6.8 (npm `@moonrepo/cli`) |
| Claude Code CLI | 2.1.345 |

**Isolation.** Everything ran under `<scratch>` (the session scratchpad's
`manual3/`): root, child, ticket and project homes; local bare remotes;
`SKILL_MANAGER_SHARED_STORE=<scratch>/store`; `SKT_ROOT_HOME`, set before the
first skt command; `GIT_CONFIG_GLOBAL`; and a gateway on port 51963. Agent
directories defaulted to each home's parent, with `CLAUDE_CONFIG_DIR`,
`CLAUDE_HOME`, `CODEX_HOME` and `GEMINI_HOME` unset. The MAN2-18 runs used
`HOME=<scratch>/fakehome` with the agent variables pointed under it. No graph
was run and no process outside this pass was signalled.

**Side effects outside scratch:**

- install logs under the system temp directory;
- moon's `~/.moon`;
- the jbang, uv and npm download caches.

The mtimes of `~/.claude/settings.json`, `~/.codex/config.toml`,
`~/.claude/skills`, `~/.codex/skills`, `~/.skill-manager/installed` and
`~/Library/Caches/skill-manager` were unchanged at the end. `~/.claude.json`
changed during the pass, and one string in it matches the scratch directory's
name. Reading which key holds it was denied by a permission check and not
retried. The likely source is the running Claude Code session's own record of
directories it worked in. No skill-manager command was pointed at `~` as an
agent directory.

The scratch tree (3.2 GB apparent, mostly copy-on-write clones and bundled
package managers) was left in place.
