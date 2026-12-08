# monorepo-cache: the four goals, evaluated (MRC-15)

One fresh run of each goal's harness on the integrated epic tip,
`epic/monorepo-cache` at `c48df673` (MRC-1 to MRC-14 and MRC-16 merged), with
the plugin checkout `tla-spec-dev` at `d84992f8`. 2026-12-07, macOS arm64,
10 cores. Other sessions were on the host throughout; the load average is
recorded with every reading, and this ticket ran one heavy thing at a time.

Each goal's own README has the commands, the raw outputs and what was not
measured. This page is the summary and the deferred census.

Verdicts are `met`, `not met` or `not measured`. Nothing was rerun to change a
verdict, no target or assertion was edited, and no product code, graph node or
model file was changed by this ticket.

## Summary

| Goal | Clause | Kind | Baseline | Measured | Target | Verdict |
| --- | --- | --- | --- | --- | --- | --- |
| [GOAL-one-repo-one-commit](GOAL-one-repo-one-commit/README.md) | graph passes end to end, no skipped node | integration | no such graph | `mono-repo`: 18 of 18 nodes, 184 of 184 assertions, no node skipped | green, no skipped node | met |
| | one checkout; members loaded with no error record; derived data and `skt status` name source paths and targets; one publish commit covering source and two units; a second home syncs it | | an in-tree unit is a `LOCAL_DIR` copy that cannot be synced or published | each observed by a named assertion in that run | all five | met (five rows in the goal's README) |
| [GOAL-worktree-home-costs-less](GOAL-worktree-home-costs-less/README.md) | (a) skill-script private bytes, second home under `shared` | perf | 67,108,864 | 0 (both runs) | PROPOSED: at least 90% fewer | met (proposed target) |
| | (a) npm private bytes | | 68,237 | 0 (both runs) | PROPOSED: at least 90% fewer | met (proposed target) |
| | (a) uv-tools private bytes | | 8,652 | 25,563 (both runs) | PROPOSED: at least 90% fewer | **not met** (proposed target): higher, not lower |
| | (b) every layer decides as declared | | no description existed | 5 of 6 layers measured, all 5 decide; the mono-repo layer is not exercised by the layers node | every layer decides as declared | **not met as written**: 5 met, 1 not measured |
| | (c) `cheap` create, free space | | 67,988 to 68,044 KiB | 148 KiB (both runs) | PROPOSED: at least 90% less | met (proposed target) |
| | (c) `cheap` create, wall time | | 18.8 to 28.3 s | 11.9 s (both runs); the same runs' default create 16.6 to 16.9 s | PROPOSED: at most half | **not met** (proposed target): 70% to 72% of the same run's default |
| | (c) `full` reproduces the baseline, disk | | 67,988 to 68,044 KiB; 67,185,753 private bytes | 67,988 to 68,036 KiB; 67,185,754 | PROPOSED: within 1% | met (proposed target) |
| | (c) `full` reproduces the baseline, wall time | | 18.8 to 28.3 s | 16.6 to 16.9 s | PROPOSED: within 1% | **not met** (proposed target) read literally: 10% to 12% faster than the baseline's fastest run, at a third of its load |
| | (c) `skt ticket new` itself | | not measured | not measured: the graph drives the same seven CLI steps with the raw build | | not measured |
| [GOAL-one-hook-per-session](GOAL-one-hook-per-session/README.md) | (a) SessionStart skt registrations per tier (root / project / worktree), Claude and Codex | quality | 1 / 2 / 2 | 1 / 1 / 1 | 1 in each tier | met, for a session started at the checkout root |
| | (a) a Claude session started in a subdirectory | | | not measured (MRC-4-DF-01: it reads user scope only) | | not measured |
| | (a) whether Codex fires two enabled copies twice | | | not measured (MRC-4-DF-03: needs a model session) | | not measured |
| | (b) enablements naming an unlisted plugin | | 2 / 4 / 4 | 0 / 0 / 0 | 0 after `home refresh-plugins` | met |
| | (c) status names the owning home; the skt that ran is the owning home's | | yes / yes / yes; 1 / 0 / 0 | yes in each; 1 / 1 / 1 | yes in each tier | met |
| [GOAL-model-is-current](GOAL-model-is-current/README.md) | (a) modules named by the manifest | quality | 1 of 10 | accepted model: 1 of 10. Desired model: 16 of 16 | 10 of 10 plus the epic's | **not met** on the accepted model (not promoted); met on the desired model |
| | (b) removed behaviour still modelled | | 4 actions, 5 variables | accepted: 4 and 5. Desired: 0 and 0 | 0 | **not met** accepted; met desired |
| | (c) command families with no catalog entry | | 6 of 28 | accepted: 8 of 30. Desired: 0 of 30 | 0 | **not met** accepted; met desired |
| | (d) configurations as declared | | 0 of 99 declared | accepted: 0 of 99 declared. Desired: 154 of 154 declared, 153 of 154 as declared, `MC_program_promotion.cfg` timed out at 1,800 s | every configuration as declared | **not met** on either |
| | (d) the model's tests | | 11 passed | 1 failed, 10 passed (both test directories) | green | **not met**: two backlog YAML files of this epic do not parse |

### What the owner is being handed

1. **GOAL-one-repo-one-commit** is met.
2. **GOAL-worktree-home-costs-less**: the disk claims hold (a second home
   under `shared` costs 96% less free space; `cheap` costs 148 KiB). Two
   proposed targets miss as written: uv-tools per class (25 KiB, higher than
   private) and the `cheap` wall time (a 28% saving, not 50%). The targets are
   proposed and unanswered, so each miss is against a number the owner has not
   agreed. Clause (b) is one layer short of measured.
3. **GOAL-one-hook-per-session** is met in the graph's fixture. Two gaps stay
   not measured, as MRC-4 recorded them.
4. **GOAL-model-is-current** is not met as stated, because the accepted model
   has not been promoted. On the desired model three clauses are met and (d)
   misses on one TLC timeout and one red test. Before promotion the epic agent
   also has 100 reported model differences to absorb or dismiss: the table in
   that goal's README.

### The whole-tree floor

| Check | Result |
| --- | --- |
| Default sweep, `python3 test_graph/run-graphs.py`, sweep `20261207-235737` | selected 29, executed 29, passed 28, failed 1, not run 0 |
| The red | `onboard`: `onboard.completed` / `onboard_exit_zero`. deploy-helm's `computeq` install fails with `ImportError: cannot import name 'LoggingHandler' from 'opentelemetry.sdk._logs'`. Environment, an upstream release; DEF-MRC16-001, still open |
| `*.global.home.untouched` nodes | green: `onboarding` and `ticket-lifecycle` both passed |
| Opt-in graphs | `session-hooks` run separately and green (above); `hyper-experiments` and `cheap-checks` not run |
| `jbang RunTests.java` | ALL PASSED: 190 suites, 2,005 cases, 0 failed |
| `uv run --with pytest pytest specs/program_model/tests -q` | 1 failed, 10 passed (DEF-MRC15-004) |

Evidence: `results/epic-monorepo-cache/tickets/MRC-15/`. Load average during
the sweep: 8.05 at the start, 9.89 at the end.

## Deferred census

Every file under `results/epic-monorepo-cache/deferred/` was read. Nothing is
closed or re-ranked here; "State" is the file's own latest disposition
(`fixed-inline`, `fixed-in-ticket`, `resolved` and `decided` read as closed;
`recorded`, `deferred` and no disposition as open). An id restated by a later
ticket is one row, with the dispositions in order.

**Totals: 59 findings in the per-ticket files (67 entries; 8 are
restatements), 46 open, 1 fixed in part, 12 closed; and 5 epic-agent findings
in `backlog.yaml`. By severity as the files state it: major 2 (1 open), medium
14 (13 open), low 23 (20 open), minor 20 (13 open).**

**Blocking: no finding in any file carries a blocking flag or a `blocking`
disposition.** What reads as blocking for the goals, by this evaluation:

- DEF-MRC15-003 / DEF-MRC1-001 / DEF-EPIC-002 (medium): clause (d) of
  GOAL-model-is-current cannot read "every configuration as declared" until
  `MC_program_promotion.cfg` is bounded or run to completion.
- DEF-MRC15-004 (medium): the model's tests are red on the epic tip.
- MRC-7-DF-01 is the one open finding marked `major`. Its condition no longer
  reads (clause (c) is 0 of 96 on the desired model); its file still says
  `deferred`.

Three things about the files themselves:

- `MRC-14.yaml` and `MRC-16.yaml` are not valid YAML (DEF-MRC15-004); their
  rows below were read by pattern, not by a YAML parser.
- `backlog.yaml` says `findings: []` and carries its five entries as comments,
  so nothing that parses the file sees them.
- The files use two severity scales (`low`/`medium` and `minor`/`major`) and
  two id shapes; MRC-4's entries state no owner and, but for one, no
  disposition.

### Epic-agent findings (`backlog.yaml`, in comments)

| Id | Severity | Owner | State | One line | Note from this evaluation |
| --- | --- | --- | --- | --- | --- |
| DEF-EPIC-001 | not stated | epic agent | open (recorded) | CI: every touched graph fails at `:validationPlanGraph` with a describe failure of a plugin standard node; a false red on PR graph jobs | not measured here: this ticket ran no CI job |
| DEF-EPIC-002 | not stated | epic agent | open ("needs a follow-up ticket") | `MC_program_promotion.cfg` gives TLC no verdict in 1,800 s on the accepted or desired model | re-measured, still so (DEF-MRC15-003) |
| DEF-EPIC-003 | not stated | epic agent | open as recorded | `onboarding.bootstrapped` false red: the clone holds the manifest-declared unit too | MRC-16's evidence says the node was fixed (`540f94ed`); `onboarding` passed in this ticket's sweep |
| DEF-EPIC-004 | not stated | epic agent | open as recorded | `sync.settles.scaffold.tree.does.not.strand.baseline` returned a bare pass; a false red | MRC-16's evidence says fixed (`dd70748e`); `sync-settles` passed in this ticket's sweep |
| DEF-EPIC-005 | not stated | epic agent | open as recorded | `ticket.lifecycle.global.home.untouched` red when another session moved the real agent home | green in this ticket's sweep |

### Per-ticket findings

| Id | Filed in | Severity | Owner (latest) | State | Disposition as recorded | One line | Note from this evaluation |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DEF-MRC1-001 | MRC-1 | medium | MRC-15 | open | recorded | MC_program_promotion.cfg gives no verdict in 30 minutes, so clause (d) cannot read "every configuration as declared" for it. | re-measured here: still no verdict in 1,800 s (DEF-MRC15-003) |
| DEF-MRC1-002 | MRC-1 | low | epic agent | open | recorded | run_tlc.sh takes exactly two arguments, so a probe config cannot be given -continue through it. |  |
| DEF-MRC1-003 | MRC-1 | low | epic agent | open | recorded | specs/program_model/tests hardcode specs/program_model, so the desired model has no contract test until promotion. |  |
| DEF-MRC1-004 | MRC-1 | low | epic agent | open | recorded | Slice modules still say SkillManager.tla is carried "byte-for-byte" and one names an action it does not define. |  |
| DEF-MRC2-001 | MRC-2 | low | none stated | open | recorded | `tlc2 -continue -config GitHistoryInternal_probe_reach.cfg GitHistoryInternal.tla` exits 255, not with a clean completion. TLC throws … |  |
| DEF-MRC3-001 | MRC-3 | low | MRC-3 | closed | fixed-inline | test_graph/build.gradle.kts opened with "TWENTY-EIGHT integration test graphs" while 29 were registered. |  |
| DEF-MRC3-002 | MRC-3 | medium | epic agent | open (fixed in part) | fixed-inline for agentic-cache; recorded and left for any other graph | `skill-manager install` into a scratch home starts a virtual MCP gateway that nothing stops, and it outlives the graph run. |  |
| DEF-MRC3-003 | MRC-3 | medium | MRC-15 | open | recorded; mitigated inside this ticket's graph | The goal's stated metric, a `df -k` free-space delta, cannot be read on the host volume while other graphs run. | every reading of this ticket was taken on a dedicated volume |
| MRC-4-DF-01 | MRC-4 | minor | none stated | open | none stated | Claude Code applies a checkout's `.claude/settings.json` only to a session started IN that directory. A session started in a subdirectory of a project or worktree … | reported not measured under GOAL-one-hook-per-session |
| MRC-4-DF-02 | MRC-4 | minor | none stated | open | none stated | Codex keeps hook trust state (`[hooks.state."<plugin>@<marketplace>:..."]`) in the USER config even for a project home's marketplace. A project or worktree refresh … |  |
| MRC-4-DF-03 | MRC-4 | minor | none stated | open | none stated | Whether Codex runs the hooks of two enabled copies of one plugin twice was not measured; it needs a model session. Claude Code registers hooks once per plugin NAME and … | reported not measured under GOAL-one-hook-per-session |
| MRC-4-DF-04 | MRC-4 | minor | none stated | closed | fixed-inline | Both hook scripts read the session id from `$CLAUDE_SESSION_ID`, which the agent does not set (the id is in the hook input on stdin). Every line in … |  |
| MRC-5-DF-01 | MRC-5, restated in MRC-8 | major | MRC-8 | closed | deferred -> fixed-inline | `home clone` writes `lazy_artifacts` into every copy, and that key is the home's own layer for skill-script, uv-tools, npm, tools and pm. In a cloned home the project, … |  |
| MRC-5-DF-02 | MRC-5, restated in MRC-8, restated in MRC-11 | minor | MRC-11 | closed | deferred -> fixed-inline | The tier default of `lazy_artifacts` (on for every home but the operator root when the key is not declared) is not a description layer. A non-root home with no … |  |
| MRC-5-DF-03 | MRC-5 | minor | epic agent | open | deferred | The issue's assignment block and the canonical plan disagree about this ticket's model surface, and there is no ticket-local spec workspace. |  |
| DEF-MRC6-001 | MRC-6 | low | MRC-6 | closed | fixed-inline | `install github:owner/repo#ref` put the fragment into the clone URL. |  |
| DEF-MRC6-002 | MRC-6 | medium | MRC-10 | open | recorded | A subpath-installed unit reaches a child home as a plain copy; CHECKOUT materialization and `unit publish --child-home` refuse it. |  |
| DEF-MRC6-003 | MRC-6 | low | epic agent | open | recorded | The artifact ledger reads a subpath unit's recorded commit as UNVERIFIABLE. |  |
| DEF-MRC6-004 | MRC-6 | low | MRC-10 | open | recorded | Install exclusions declared by a unit below the repository root are not applied to the clone. |  |
| MRC-7-DF-01 | MRC-7 | major | epic agent | open | deferred | The desired model's command catalog does not hold the three command paths this ticket adds, so GOAL-model-is-current clause (c) reads 1 of 29 families (3 of 86 command … | the condition no longer reads: clause (c) is 0 of 96 paths on the desired model in this ticket's run |
| MRC-7-DF-02 | MRC-7, restated in MRC-11 | minor | epic agent | open | deferred | A skill-script that writes outside `cache/` and `bin/cli` of the home it is given cannot be shared whole. The store entry holds what the script left under those two … |  |
| MRC-7-DF-03 | MRC-7 | minor | epic agent | open | deferred | The skill-script install fingerprint (`skill-script-v1`) covers the `skill-scripts/` tree, the script path and its args, not the rest of the unit. Keyed by it alone, as … |  |
| MRC-7-DF-04 | MRC-7 | minor | MRC-8 | closed | resolved | The shared-store graph node removed `lazy_artifacts` from each clone by hand because of MRC-5-DF-01. MRC-8 (#471) merged ahead of this ticket and the cloner no longer … |  |
| MRC-8-DF-01 | MRC-8, restated in MRC-11 | minor | MRC-11 | closed | deferred -> fixed-inline | The legacy `lazy_artifacts` key does not shape a clone. `home clone --lazy-artifacts true` carries `pm/` as it always did, and `cache describe` of that copy then reports … |  |
| MRC-8-DF-02 | MRC-8, restated in MRC-11 | minor | MRC-11 | closed | deferred -> fixed-inline | Nothing records that a class was shaped as a link. A link is "declared" when the description resolves the class to link now and the link names the parent's path. After … |  |
| MRC-8-DF-03 | MRC-8 | minor | epic agent | open | deferred | The plan and the issue name different TLA conflict keys for this ticket: `ticket_plan.yaml` says `CacheInternal.tla/clone-and-links`, issue #471 says … |  |
| MRC-9-DF-01 | MRC-9 | minor | epic agent | closed | decided | Sharing `pm/` through the store is not worth building. `pm = "shared"` is accepted and changes nothing; `cache describe` says so. |  |
| MRC-9-DF-02 | MRC-9, restated in MRC-11 | minor | epic agent | open | deferred | A uv tool built into the store gets uv's long-path entry script, where a private install in the same home gets a plain `#!` line. The store's staging path is long enough … | same class as DEF-MRC15-001 |
| MRC-9-DF-03 | MRC-9, restated in MRC-11 | minor | MRC-11 | closed | deferred -> fixed-inline | The store does not rewrite a text file over 8 MiB when it materializes, and says nothing. A skill-script entry holding such a file that spells the build directory is … |  |
| DEF-MRC10-001 | MRC-10 | medium | MRC-10 | closed | fixed-inline | Two members with one bare name projected to one agent directory, and the later install replaced the earlier one's link without a word. |  |
| DEF-MRC10-002 | MRC-10 | medium | epic agent | open | recorded | A skill project cannot declare a mono-repo; `project resolve` installs none. | the PR of MRC-12 (#489) says it added the declaration; not verified here |
| DEF-MRC10-003 | MRC-10 | low | MRC-12 | open | recorded | Four lookups still walk the unit directories themselves instead of asking UnitLocator. |  |
| DEF-MRC10-004 | MRC-10 | low | epic agent | open | recorded | Every git install clones twice when it is not a mono-repo, once blobless to look for the manifest. |  |
| DEF-MRC10-005 | MRC-10 | low | epic agent | open | recorded | Install exclusions a member declares are not applied; the checkout is the whole repository (answers DEF-MRC6-004). |  |
| MRC-11-DF-01 | MRC-11 | minor | MRC-12 | open | deferred | `cache apply` does not reshape `repos`. A whole-home apply skips the class with a note; `cache apply --class repos` is refused (exit 1) saying that a checkout is moved … |  |
| MRC-11-DF-02 | MRC-11 | minor | epic agent | open | deferred | The desired model does not hold what this ticket was told to refine. The assignment names `ApplyNeverDeletesUniqueContent`, `ApplyingTwiceChangesNothing`, … |  |
| MRC-11-DF-03 | MRC-11 | minor | epic agent | open | deferred | `cache report` measures private bytes on macOS only (`getattrlist` `ATTR_CMNEXT_PRIVATESIZE`). On Linux it reports `private_bytes: null`, `measured: false` and the … |  |
| MRC-11-DF-04 | MRC-11 | minor | epic agent | open | deferred | The `skt status` cache line compares the applied shape with the two tables of `home.policy.toml` only (`[cache]` and `[cache.creation]`). A change in the project, … |  |
| MRC-11-DF-05 | MRC-11 | minor | MRC-15 | open | deferred | No `cache apply` transition has been executed against a real uv or npm, and the new graph node has not been run. The unit suite drives every transition with a real … | the `agentic.cache.apply.report` node ran on a volume of its own in both runs here and passed; real uv and npm transitions of `cache apply` are still not exercised |
| DEF-MRC12-001 | MRC-12 | medium | epic agent | open | recorded | Nothing outside this repository calls `repo release` before a child home's directory is deleted. |  |
| DEF-MRC12-002 | MRC-12 | medium | epic agent | open | recorded | The primary clone's "a home links to it" refusal sees only linking homes the child-home registry can reach. |  |
| DEF-MRC12-003 | MRC-12 | low | epic agent | open | recorded | Bare `sync` does not move a mono-repo that is the project's own checkout; it only re-reads its members. |  |
| DEF-MRC12-004 | MRC-12 | low | epic agent | open | recorded | Only the marketplace fingerprint uses a member's git tree as its cheap identity. |  |
| DEF-MRC13-001 | MRC-13 | medium | epic agent | open | recorded | Every home that builds installs its own copy of the runner; about 55 MiB of free space per home, measured. | side measurement here: with `npm = "shared"` a second home's runner costs 36 KiB, not 46,128 KiB |
| DEF-MRC13-002 | MRC-13 | medium | epic agent | open | recorded | The runner has no "would this hit" query, so a target artifact is never reported current. |  |
| DEF-MRC13-003 | MRC-13 | low | epic agent | open | recorded | Two separate clones of one repository share one runner store; concurrent writers to it were not measured. |  |
| DEF-MRC13-004 | MRC-13 | low | epic agent | open | recorded | A home made by `home clone` has no CLI pin until `home shims` runs, and `skt moon` needs the pin. |  |
| DEF-MRC14-001 | MRC-14 | medium | epic agent | open | recorded | The git-issue-workflow close script does not call `repo release`; skt does it around that script. |  |
| DEF-MRC14-002 | MRC-14 | low | epic agent | open | recorded | Derived data is reported stale, not rewritten, after a move skill-manager did not make. |  |
| DEF-MRC14-003 | MRC-14 | low | epic agent | open | recorded | A target's last-run state in the derived file is as of generation; a run does not rewrite the file. |  |
| DEF-MRC14-004 | MRC-14 | low | epic agent | closed | fixed-in-ticket | `home verify` walks cache/ although `home clone` never copies it, so a child's derived file naming its parent's clone failed the clone. |  |
| DEF-MRC15-001 | MRC-15 | low | epic agent | open | recorded | GOAL-worktree-home-costs-less clause (a), uv-tools: a second home under mode shared holds MORE private bytes in the uv-tools class than a private home, not at least 90% … |  |
| DEF-MRC15-002 | MRC-15 | low | epic agent | open | recorded | GOAL-worktree-home-costs-less clause (c), wall time: creating a home under profile cheap takes 11.9 s, which is 70% to 72% of the same run's default create, not at most … |  |
| DEF-MRC15-003 | MRC-15 | medium | epic agent | open | recorded | GOAL-model-is-current clause (d): MC_program_promotion.cfg, declared pass, gave TLC no verdict in 1,800 s on the desired model. Restates DEF-MRC1-001 and DEF-EPIC-002 … | restates DEF-MRC1-001 and DEF-EPIC-002 |
| DEF-MRC15-004 | MRC-15 | medium | epic agent | open | recorded | The model's test suite is red on the epic tip: 1 failed, 10 passed, in specs/program_model/tests and in specs/desired_program_model/tests. Two backlog files of this epic … |  |
| DEF-MRC16-001 | MRC-16 | medium | epic agent | open | recorded | The `onboard` graph is red on an upstream dependency release, not on anything in this repository. | `onboard` is still red for this cause in this ticket's sweep |
| DEF-MRC16-002 | MRC-16 | low | epic agent | open | recorded | The mono-repo layer of the cache description is still not exercised by `agentic.cache.description.layers`. | bears on GOAL-worktree-home-costs-less clause (b): 5 of 6 layers measured |
| DEF-MRC16-003 | MRC-16 | low | epic agent | open | recorded | `home repair` does not examine a mono-repo member's projection ledger for the orphaned-record finding. |  |
| DEF-MRC16-004 | MRC-16 | low | epic agent | open | recorded | Several graph nodes are sensitive to host load; this ticket's runs saw a one-minute load average of 10 to 43. |  |
