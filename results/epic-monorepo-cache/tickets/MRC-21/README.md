# MRC-21: what the manual acceptance pass found, fixed (#504)

The manual pass (`results/epic-monorepo-cache/manual-acceptance/`) drove the
integrated epic as a user and recorded fourteen findings, MAN-1 to MAN-14.
Each was reproduced as a failing test before its fix, by the in-ticket rules of
`results/epic-monorepo-cache/attribution/step-size.md`.

| outcome | findings |
| --- | --- |
| fixed | MAN-1, MAN-2, MAN-3, MAN-4, MAN-5, MAN-6, MAN-7, MAN-8, MAN-9, MAN-10, MAN-13, MAN-14 |
| fixed in part, rest deferred | MAN-11 (refused and reported; existing entries not removed), MAN-12 (the working remedy is printed; the rerun does not recover) |
| not reproduced | none |

What was left open: `results/epic-monorepo-cache/deferred/MRC-21.yaml`.

Two repositories: the product (this one) and the `tla-spec-dev` plugin
(MAN-7, MAN-14 and the skill text of MAN-5), which has its own pull request
against the plugin's `epic/monorepo-cache`.

## Per finding

Test classes are under `src/test/java/dev/skillmanager/`. "red" says how the
test was seen failing: against the tree before the fix, or with the fix's one
deciding line switched off (the test needs an API the fix adds).

| id | reproduced | fix | pinning test |
| --- | --- | --- | --- |
| MAN-1 | yes. `artifacts/ArtifactBuildTest`: "build plans the shim without --force: [cli-shim:pip/alpha-pkg]"; `artifacts/LazyArtifactHomeTest`: the wrapper carried verbatim | `HomeCloner.missingReferencesIn` also reads a home-relative path a shell wrapper assigns (`rel="cache/…"`, `"$home/cache/…"`) that the home does not hold. One reader, so: the clone makes the entry point a cold shim, `build` sees it stale and rebuilds without `--force`, `home verify` reports `<entry> -> <path>`. Docs say nothing is built on demand | `ArtifactBuildTest` "MAN-1: a wrapper that reaches its tree by a relative path is stale once the tree is gone", "MAN-1 COMPANION: prose and other homes' relative paths are not read as missing trees"; `LazyArtifactHomeTest` "MAN-1: a wrapper that names its tree relative to the home is made cold by a clone too"; graph node `home.clone.relative.wrapper.is.buildable` |
| MAN-2 | yes. `policy/CacheApplyReportTest`, with the proof switched off: `expected [REMOVE_TREE, KEEP_ASIDE, REMOVE_BIN] but was [REMOVE_TREE, REMOVE_BIN]` | entry points are under proof-before-delete. Each install and materialization records the entry point it wrote (`TreeRecord`, one file). Before `-> none`, `-> lazy` or a re-materialization replaces `bin/cli/<name>`, a file nothing proves is the install's is copied to `bin/cli/.<name>.kept-<digest>` (`keep-aside` step) and named in a warning | `CacheApplyReportTest` "MAN-2: -> none and -> lazy keep a copy of an entry point nothing proves is the install's", "MAN-2: a failure after the copy was kept puts the entry point back and leaves no copy" |
| MAN-3 | yes, on the base commit: `repo show` shared, `cache describe` private (observed private), `applied-shape.json` private, holding worktree | `policy/ReposShape` is the one reader of the class: per repository, from its record and checkout. `cache describe`, `cache report`, `cache apply` and the clone's shape record use it; `skt status` prints the record | `monorepo/MonoRepoCacheClassTest` "MAN-3: a cloned home holding a worktree says repos shared in describe, report, the record and repo show", "MAN-3: link, private and the root's primary clone each read the same in every surface"; graph node `mono.repo.manual.pass.remedies` |
| MAN-4 | yes. `monorepo/MonoRepoSyncPublishTest`: the member is not in the agent's skills directory after resolve | the projection of placed units no longer rides on the gateway: `SyncAgents` runs with no gateway and skips only the agents' MCP entry | `MonoRepoSyncPublishTest` "MAN-4: project resolve with no gateway projects the members of a project that is a mono-repo"; graph node `mono.repo.manual.pass.remedies` |
| MAN-5 | yes, on the base commit: after `cache set repos shared` and `cache apply` the holding is still link and the class outcome is SKIPPED | `cache apply` gives a link-held repository a checkout of its own (`provision-checkout`: the provisioning `home clone` does), drops the home from the primary's linkers, and the refusal prints both commands | `MonoRepoCacheClassTest` "MAN-5: the remedy a link-held repository's refusal prints gives the home its own checkout", "MAN-5: nothing at repos/<name> is replaced; the apply fails and the home still links", "MAN-5: a checkout that is not a link is never moved by cache apply; the note names the verbs"; graph node `mono.repo.manual.pass.remedies` |
| MAN-6 | yes. `monorepo/MonoRepoDerivedDataTest`: a FILE_CONTENT leak on `cache/mono-repos/acme.json` for a destination named `root-home-x` beside `root-home` | `store/PathMention`: a path is mentioned only where it ends at a segment boundary. Used by the clone's leak walk, `HomeProvenance` and `MonoRepoDataGenerator`; the other prefix tests in `policy/` and `store/` are `Path.startsWith`, which is already by component. A clone that fails verification releases its links, so it is not left on the primary's list of linkers | `MonoRepoDerivedDataTest` "MAN-6: a clone into a directory whose name extends the source home's name verifies"; `MonoRepoCacheClassTest` "MAN-6: a clone that fails verification is not left noted as a linker of the source's clone" |
| MAN-7 | yes, in the plugin: `tests/test_relay.py` asserting the real flag failed; a scan found 5 sites | plugin: `--home` in `check.py`, `artifacts.py`, `publish.py`, `references/check-and-staleness.md` | plugin `test_the_refusal_fix_is_chosen_from_the_homes_the_refusal_names`, `test_no_printed_remedy_names_an_option_home_shims_does_not_have` |
| MAN-8 | yes. `CacheApplyReportTest`: "the plan lists pm before the classes that need it: [SKILL_SCRIPT, UV_TOOLS, NPM, TOOLS, PM, UNITS, REPOS]" | classes are planned, listed and reshaped in dependency order (`CacheReshaper.APPLY_ORDER`: pm, tools, skill-script, uv-tools, npm, units, repos) | `CacheApplyReportTest` "MAN-8: pm is reshaped before the classes whose backends need it, so one apply is enough" |
| MAN-9 | yes, on the base commit: `repos private ... acme: worktree (shared)`; `repos link ... nothing to link ... acme: link (link)`; `[cache.creation] [cache.creation]` | the clone's repos row states the mode the repositories were given; a linked repository is not called "nothing to link"; the creation layer's table is named once | `MonoRepoCacheClassTest` "MAN-9: the clone's repos line is one statement, and a creation source is named once" |
| MAN-10 | yes. `MonoRepoSyncPublishTest`, with the exclusion switched off: the left-out list holds `.claude/settings.json, .skill-manager/...` around `stray.txt` | files under the publishing home's store and agent directories inside the checkout are counted, not listed; a `--path` under them is still committed. A dry run with no opener does not promise a pull request | `MonoRepoSyncPublishTest` "MAN-10: case-1 publish does not list the project's own home as changed paths outside the members"; graph node `mono.repo.manual.pass.remedies` |
| MAN-11 | yes. `project/PluginEnablementsTest`, with the guard switched off: no agent detected, drivers asked to register at user scope | `home refresh-plugins`, and the plugin refresh of `sync`/`install`, do not register an agent whose config directory is the user-scope one when the home is not the root home; the command exits 1 naming the variable and this home's own directory. `--report` prints a `STALE:` line (and a metric) for a plugin enabled at user scope from several skill-manager marketplaces | `PluginEnablementsTest` "MAN-11: refresh-plugins refuses to register a non-root home's plugins at the user scope", "MAN-11: the session report names a plugin enabled at user scope from several homes" |
| MAN-12 | in part. The kill was not re-run. The halt the rerun meets was: `effects/HandlerSubstitutabilityTest` failed asking for `skill-manager sync widget` in it | the halt names `skill-manager sync <unit>` (what completes an interrupted install) before `remove` | `HandlerSubstitutabilityTest` "RejectIfAlreadyInstalled HALTS when unit present on disk" (skill and plugin) |
| MAN-13 | doc. `MonoRepoSyncPublishTest`'s case-1 tests write `skill-project.toml` first, as the node did | `docs/mono-repo.md`: a project that is a mono-repo still needs `skill-project.toml` with a `[project]` table; the example is given | none (prose) |
| MAN-14 | doc | plugin `skills/mono-repo/SKILL.md`, `skt ticket new --help`; here `docs/cache-description.md` ("What is and is not built") and the `cache describe` note | none (prose) |

## Design choices

Where the behaviour was a choice, the conservative one was taken.

1. **MAN-2: keep, never refuse.** An entry point nothing proves is the
   install's is copied aside and the class proceeds. Refusing would leave a
   home half-reshaped over a file the operator may not know exists; deleting
   it is the finding.
2. **MAN-5: one move only.** `cache apply` turns a link into a checkout and
   moves no other checkout. Every other change of holding deletes a checkout
   and stays with `repo release`, whose custody check it is. `apply_needed`
   lists `repos` only for the move apply makes; any other mismatch is shown
   not in sync with a note naming `repo release` and the install.
3. **MAN-5: nothing at `repos/<name>` is replaced.** The step refuses and the
   class fails with the home still linking.
4. **MAN-6: a failed clone's link is released, its checkouts are not.** The
   copy is left in place as before. A link holds no bytes: the copy's record is
   marked `released` first and the note in the primary is dropped after (a
   record that says "link" with no note would let the primary be removed under
   it). Nothing is deleted; `repo release` drops the records (R2). A worktree or clone the failed copy was given is kept, with its
   records.
5. **MAN-1: the pruner does not use the new reading.** `CliShimPruner` deletes
   on "this entry names a path the home does not hold". A relative reference
   is read from an assignment and is enough to report and rebuild; it was not
   made a reason to delete a file. No build on demand (deferred, DF-01).
6. **MAN-11: refuse, exit 1.** The registration is not made at all, for that
   agent only. A home with its own agent directories, and the root home, are
   untouched; no entry is removed from the operator's settings (DF-03).
7. **MAN-12: print the remedy.** The rerun still halts (DF-02).
8. **MAN-3: an applied-shape record written before this ticket is not
   rewritten.** `cache describe` reads the holdings, so it is right in such a
   home; the record's `repos` row (what `skt status` prints) is restated by the
   next clone or apply that touches the class.

## Data-loss check

Every place this ticket deletes, moves or overwrites a file or tree, the proof
that comes first, and the test in which the proof fails and nothing is lost.

| change | what is removed or overwritten | proof before it | test where the proof fails |
| --- | --- | --- | --- |
| `CacheReshaper` REMOVE_BIN, COLD_SHIM, MATERIALIZE over an existing `bin/cli/<name>` | the entry point | `whyEntryPointUnproven` is null: the file is what an install or materialization recorded (`cache/tree-records/bin__cli__<name>.json`), or the parent home holds the same bytes there, or it is an unchanged copy of the store entry's; a link and a cold shim need none | "MAN-2: -> none and -> lazy keep a copy of an entry point nothing proves is the install's": an edited wrapper is copied to `.<name>.kept-<digest>` first, byte for byte. "MAN-2: a failure after the copy was kept …": the original is put back |
| `CacheReshaper.provisionCheckout` (new) | nothing; it creates `repos/<name>` | `repos/<name>` holds nothing (`ProvisionHomeCheckout` refuses otherwise). On a failure, only a checkout this step placed is removed, and only while the home's records still say link | "MAN-5: nothing at repos/<name> is replaced; the apply fails and the home still links": a file put there first is intact, outcome FAILED, the parent's checkout untouched |
| `HomeCloner.releaseLinksOfFailedClone` (new; R2 changed it) | in a copy that failed verification: nothing is deleted. The repository's own record is rewritten with `checkout = "released"` (holding none), then the copy's line in the primary's linkers note is dropped. Member records, `installed/<repo>/` and the derived data stay for `repo release` | the holding is LINK, so the copy holds no checkout; the record is marked before the note is dropped, so no record says link without the note | "MAN-6: a clone that fails verification …": the record is `released`, both member records and `installed/acme/` stand, and `repo release` then drops them; a failed copy given a WORKTREE keeps the worktree and its record. Red with the earlier `MonoRepos.forget` call put back: `No value present` |
| `HomeCloner.replaceAll` boundary (R1) | in the COPY only: a mention of the source home followed by `.` and a non-name character (`<home>.` ending a sentence) is now rewritten to the destination, as the leak walk now counts it | `PathMention.endsSegment`: the same rule the walk detects by; `<home>.bak`, `<home>-x`, `<home>..old` are not rewritten | `PathMentionTest` "R1 COMPANION: a longer name is not a mention of the home"; `MonoRepoDerivedDataTest` MAN-6 (`<source>.bak` is no leak) |
| `CacheReshaper` repos apply, preflight and partial failure (R4) | nothing. The preflight refuses before any step; after a partial failure the repository already given its checkout keeps it | `requireAbsentOrEmpty` for every repository before the first move | "R4: a second repository that cannot be given a checkout leaves every repository linking": no `repos/acme` was made, the operator's file in `repos/zeta` is intact |
| `cache/applied-shape.json` `repos` row (R3, R4) | the row is overwritten with `mixed` when the holdings differ, also after a partial apply | a record, not data: restated from the holdings (`ReposShape.applied`) | "R3: …records repos as mixed", "R4: a failure after one repository …" |
| `HomeCloner.writeColdShims`, now reached by relative wrappers | in the COPY only, the wrapper is replaced by a cold shim | the path it assigns is absent from the copy, and the copy's ledger has an artifact whose output is that entry point (no row: left as it is and reported) | "MAN-1: a wrapper that names its tree relative to the home is made cold by a clone too" asserts the source home's wrapper is untouched; "MAN-1 COMPANION" is the reading refusing prose, comments and another home's path |
| `CliShimPruner` | unchanged | its proof is deliberately not widened (`missingAbsoluteReferencesIn`) | existing `CliShimPrunerTest` |
| `TreeRecord.forget` for a removed entry point | the record file of an entry point the same step removed | the entry point's own removal, above | as MAN-2 |

`MonoRepoPublisher`, `PluginEnablements`, `LiveInterpreter.syncAgents` and the
halt message delete nothing: the first changes a listing, the second declines
a write, the third makes links that were not made, the fourth is text.

## Review findings on PR #505

The independent review (`findings`, five) was worked on the PR. Each was
reproduced as a failing test before its fix (red with the deciding line
switched off, since the tests need APIs the fixes add), then seen green.

| id | finding | fix | test |
| --- | --- | --- | --- |
| R1 | `PathMention` treated `.` as continuing a segment, so `<home>.` ending a sentence was no leak for the clone walk or `home verify` | a dot continues the name only when a name character follows the dots; the streamed walk carries trailing dots (64 bytes) into the next read; `HomeCloner.replaceAll` uses the same rule, so what is a leak is also what the clone rewrites | `store/PathMentionTest` (3 cases: `.`+space, `.`+newline, `.` at EOF, `...`; `.bak`, `-x`, `..old`, `.d/` are not; a trailing dot at the end of a 1 MiB read); `MonoRepoDerivedDataTest` "MAN-6 …" |
| R2 | releasing a failed clone's link called `MonoRepos.forget`: member records, `installed/<repo>/`, the repo record and derived data deleted, not in the table | the record is marked `released` (`MonoRepos.PLACE_RELEASED`, holding none, reads nothing) and nothing is deleted; `repo release` drops the records | `MonoRepoCacheClassTest` "MAN-6: a clone that fails verification …" |
| R3 | the `repos` row of the applied-shape record named the home-level mode when the repositories are held in different modes | `CacheShapeRecord` writes `mixed` (no single mode) from `ReposShape.applied`; `cache apply` and `home clone` both restate the row from the holdings | "R3: a clone whose repositories are held in different modes records repos as mixed, not one mode", "R3: cache apply that leaves repositories in different modes records repos as mixed" |
| R4 | a later repository failing left the first one moved while docs said "the home still linking" | not made atomic: undoing a move would remove a worktree from the primary, put back a linkers note outside the home and restore derived data, none of it in the reshape journal. Instead every repository is checked before the first moves (the common failure changes nothing), and a failure after a move reports `repos was applied in part`, naming each repository given a checkout and each still linking; the record is restated. Docs say so | "R4: a second repository that cannot be given a checkout leaves every repository linking", "R4: a failure after one repository was given its checkout says what is left per repository" |
| R5 | the clone's `repos` row dropped its own note | the note leads again where it describes the shape the row states; "nothing to link" is no longer written for `repos` when the parent has a mono-repo checkout (MAN-9 stays fixed) | "R5: the clone's repos row keeps its own note beside the per-repository lines"; MAN-9 test unchanged |

## Model

`cache apply` giving a link-held repository a checkout changes one invariant of
the desired model, so the model moved with it:
`specs/desired_program_model/CacheInternal.tla` gains `ProvisionsFromLink`, and
`ApplyNeverReshapesAnUnmovableClass` now says apply never moves or removes a
tree of such a class (read from the journal), where it used to say apply never
applies to one. `CacheInternal_apply.cfg` lets `repos` be a link so the new
step is reached (checked: with the invariant's first conjunct negated that
configuration violates it), and `CacheInternal_regression_applyrepos.cfg`
still fails the invariant.

`python3 scripts/model_currency.py --model-dir specs/desired_program_model --check`:
16 of 16 modules, 0 removed actions still modelled, 0 of 30 command families
uncatalogued (0 of 96 command paths), 187 of 187 configurations as declared.
No command path was added.

## Validation

### Unit suite

`jbang RunTests.java` (agent-home variables unset, `SKILL_MANAGER_SHARED_STORE`
at a scratch directory): ALL PASSED, 2069 passes, 0 failed. `jbang RunMrc21.java` runs the eleven
suites this ticket touched on their own.

Plugin: `uv run pytest` in `skills/skt`: 700 passed, 3 skipped.

### Graphs, local

One at a time, `GRADLE_OPTS=-Dorg.gradle.daemon=false`,
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`, `SKILL_MANAGER_HOME`
unset. Run ids are directories under `test_graph/build/validation-reports/`.

| graph | result | run id | note |
| --- | --- | --- | --- |
| home-clone | PASSED | `20261208-211956` | holds the new node `home.clone.relative.wrapper.is.buildable` |
| mono-repo | PASSED | `20261208-211620` | holds the new node `mono.repo.manual.pass.remedies` |
| session-hooks | PASSED | `20261208-212325` | opt-in graph |
| home-integrity | PASSED | `20261208-212513` | |
| agentic-cache | PASSED | `20261208-212842` | on its own 6 GiB volume (`volume.sh create`, released after) |
| artifact-dag | FAILED, then PASSED | `20261208-213519`, `20261208-213856` | see below |

Then the default sweep, `python3 test_graph/run-graphs.py`, sweep
`20261208-214102`: `graphs_selected=29 graphs_executed=29 graphs_passed=28
graphs_failed=1`. The five graphs above passed again in it (home-clone
`20261208-215901`, artifact-dag `20261208-221201`, home-integrity
`20261208-221818`, agentic-cache `20261208-222540`, mono-repo
`20261208-223138`).

The one red graph is `onboard` (`20261208-214456`, `onboard.completed`:
`onboard exited 1`). Its log names the cause: the `computeq` skill-script of
the `deploy-helm` skill fails inside its own virtualenv with
`ImportError: cannot import name 'LoggingHandler' from
'opentelemetry.sdk._logs'`, a third-party package the script does not pin.
`cli: 16 installed, 1 failed`. No code of this ticket is on that path. It was
not re-run at the base commit, so "red before this ticket too" is inferred
from the log, not measured.

**A regression this ticket made, caught by `artifact-dag`.**
`uninstall.prunes.the.subgraph` failed on
`the_home_is_byte_comparable_to_before_the_install`:
`onlyAfter=[F cache/tree-records/bin__cli__ad-transient-tool.json 188]`. The
entry-point record MAN-2 added outlived the uninstall that removed the entry
point. `CliDependencyCleaner` and `CliShimPruner` now forget the record of what
they remove; `artifacts/ArtifactPruneTest` "MRC-21: an uninstalled tool's
entry-point record goes with the entry point" was red before that fix.

### After the review findings (R1-R5)

Commit `1fff35bc`. `jbang RunTests.java` (same environment): ALL PASSED, 2077
passes, 0 failed. Model currency `--check`: 16 of 16 modules, 0 of 30 command
families uncatalogued, 187 of 187 configurations as declared. Graphs one at a
time, as above:

| graph | result | run id |
| --- | --- | --- |
| home-clone | PASSED | `20261208-232054` |
| mono-repo | PASSED | `20261208-232308` |
| home-integrity | PASSED | `20261208-232634` |
| artifact-dag | PASSED | `20261208-232856` |
| agentic-cache | PASSED | `20261208-233110` (own 6 GiB volume, released after) |

### Second review (F1-F3)

The review of `4ea8c4c1..19632d44` found three more. Each fixed one was red
first and is green now (`MonoRepoCacheClassTest`, 13 cases).

| id | finding | disposition | test |
| --- | --- | --- | --- |
| F1 | after a failed clone released its links, `applied-shape.json` still said `link` for repos and the clone report printed `acme: link (link)` | fixed: the release returns the outcomes it changed (holding none) and the repos row is restated from the holdings, `none` when the copy holds nothing | "MAN-6: a clone that fails verification …" (record, `cache describe` applied column and report row say none and released) |
| F2 | the R4 preflight checked only that a parent home exists | fixed: it checks the parent holds each repository with a readable checkout (or as its project), as `ProvisionHomeCheckout.provision` needs | "F2: a repository the parent no longer holds is refused before any repository moves" |
| F3 | the streamed leak scan over-reports `<home>` + 64 or more dots + a name at a read boundary | deferred, MRC-21-DF-08 | none |

Commit `6330c0fc`: `jbang RunTests.java` ALL PASSED (2078 passes, 0 failed);
home-clone PASSED `20261208-235840`, mono-repo PASSED `20261209-000047`,
agentic-cache PASSED `20261209-000420` (own volume, released).

### The two new nodes, seen red and green

Each was run with the fix it pins switched off in the working tree, then with
it restored.

| node | red run | what was red | green run |
| --- | --- | --- | --- |
| `home.clone.relative.wrapper.is.buildable` | `20261208-211219`, the relative reading of `missingReferencesIn` switched off | `the_entry_point_in_the_clone_is_a_cold_shim_naming_build`, `build_rebuilds_it_without_force`, `the_tool_then_runs_from_the_clone`. The controls passed, and so did `home_verify_passes_on_the_built_clone`: the blind spot the finding names | `20261208-211956` |
| `mono.repo.manual.pass.remedies` | `20261208-211330`, the home-files exclusion of `MonoRepoPublisher.plan` switched off | `publish_dry_run_names_the_one_stray_file`, `publish_dry_run_lists_no_file_of_the_projects_own_home`; the eleven other assertions passed | `20261208-211620` |

The first version of the home-clone node put its homes beside the run's
sandbox, so the directory outlived the red run and the next run met it
(`install rc=4`). It now nests them under the sandbox, as the fixture node
does; the stray directory was removed.

### Runner

First pass: PR #505, workflow run `48168094414`, on the head that holds every code change
of this ticket (`b745f664`; the commit that adds this file comes after it and
changes nothing under `src/` or `test_graph/`):

| job | result |
| --- | --- |
| skill-manager unit tests (RunTests.java + spec models) | pass |
| virtual-mcp-gateway pytest | pass |
| test-graph: home-clone | pass |
| test-graph: mono-repo | pass |
| test-graph: doc-smoke | pass |
| graphs executed | pass |
| Lint PR title | pass |
| Lint release signal for rebase merge | **fail** |

The failing lint is not a test. The PR title this ticket was given is
`fix: ...`, which asks for a release, and the lint then wants one branch commit
whose subject is itself `fix: ...`; the commit subjects this ticket was given
start with `MRC-21:`. The two instructions cannot both be met, so the commits
were left as instructed. Rewording one subject to `fix(MRC-21): ...` turns it
green.

On the head with the review fixes: see the PR's checks (recorded in the PR
conversation; this file is committed before they run). The home-clone job once
failed at `home.clone.fixture.built` (`unitsInstalled=false`) and passed on
rerun of the same head: MRC-21-DF-07.

## Not done here

- The kill of MAN-12 and a real agent session for MAN-11 were not re-run; the
  manual pass's own reproductions stand for them.
- `skill-script = shared` and MAN-1: the rebuild is an ordinary install, which
  takes a store entry when one exists. Not measured separately.
