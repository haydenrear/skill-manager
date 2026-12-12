# MRC-16 evidence

Ticket MRC-16 (#493) of epic `monorepo-cache` (#463), branch
`feature/mrc-16-integration-fixes`: the graphs this epic wrote or touched,
run on the integrated tree, each first-run red attributed and fixed on the
side that was wrong.

The tree is `origin/epic/monorepo-cache` at `09a529ef` (MRC-1 to MRC-14
merged) with `regress/w6` merged in. The home's plugin checkout is
`tla-spec-dev` at `d84992f8`, the tip of the plugin's `epic/monorepo-cache`.
No plugin defect was found, so the plugin has no change from this ticket.

Every graph ran from the worktree root with `SKILL_MANAGER_HOME` unset,
`GRADLE_OPTS=-Dorg.gradle.daemon=false` and
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`, one invocation at a
time. Verdicts are read from each invocation's sweep ledger, never from an
exit code. The worktree is written `<worktree>` in the files here.

## Verdicts

| File | Command | Tree | Ledger |
| --- | --- | --- | --- |
| `final-sweep-default.txt` | `python3 test_graph/run-graphs.py` | `8d9019a5` | sweep `20261207-222123`: selected 29, executed 29, passed 26, failed 3, not run 0 |
| `rerun-onboarding-home-integrity.txt` | `--only onboarding --only home-integrity` | `5e7c89f8` | sweep `20261207-231916`: selected 2, executed 2, passed 2 |
| `final-sweep-agentic.txt` | `--only agentic-cache`, `AGENTIC_CACHE_VOLUME` a dedicated 6 GiB APFS volume | `5e7c89f8` | sweep `20261207-232641`: selected 1, executed 1, passed 1 |
| `final-sweep-session-hooks.txt` | `--only session-hooks` | `5e7c89f8` | sweep `20261207-233258`: selected 1, executed 1, passed 1 |
| `sweep-epic-touched-15.txt` | the 15 graphs the epic touched, before the final sweep | `a330d2e2` | sweep `20261207-214654`: selected 15, executed 15, passed 14, failed 1 (home-clone) |
| `rerun-home-clone.txt` | `--only home-clone` | `8d9019a5` | sweep `20261207-221907`: passed 1 |

The final default sweep left three graphs red. Two were fixed afterwards and
rerun green; the commits between `8d9019a5` and `5e7c89f8` change one
onboarding node and one home-integrity node and nothing else, so the other 26
verdicts were not taken again.

| Graph | Final default sweep | After the fix | Why |
| --- | --- | --- | --- |
| onboarding | FAILED | PASSED (`20261207-231916`) | node: `wt new` took over 25 s on the loaded host and printed its slow-run notice; fixed in `f6371084` |
| home-integrity | FAILED | PASSED (`20261207-231916`) | node: an assertion node returned a bare pass; fixed in `5e7c89f8` |
| onboard | FAILED | still red | environment: an upstream dependency release, DEF-MRC16-001 |

So on the final tree: 28 of the 29 default graphs green, `onboard` red for a
cause outside this repository, and both opt-in graphs the epic owns
(agentic-cache on its volume, session-hooks) green. `hyper-experiments` and
`cheap-checks` are opt-in and were not run.

Per graph, final default sweep: smoke, source-tracking,
git-latest-source-tracking, plugin-smoke, harness-smoke, doc-smoke,
project-manifest, project-resolve, project-smoke, spec-conformance,
project-child-home, home-clone, home-tripwire, checkout-home, home-sync,
ticket-lifecycle, project-env, project-libs, project-profiles, artifact-dag,
home-verdicts, sync-settles, cli-pin, honest-pins, agentic-cache (on the host
volume there) and mono-repo PASSED.

`mono-repo` ran all 18 nodes and `agentic-cache` all 15, for the first time:
before this ticket neither had got past its first failure.

`onboarding.global.home.untouched` and `ticket.lifecycle.global.home.untouched`
were green in every run that reached them (in the final default sweep the
onboarding one was skipped behind the red node before it); no other session
moved the real agent homes during those runs.

## Every red met

Origin is `node`, `product`, `plugin` or `environment`. The first five rows
were fixed on `regress/w6` by the regression agent before this ticket and are
listed because they are part of the same first run.

| Graph | Node | Origin | What was wrong | Fix |
| --- | --- | --- | --- | --- |
| mono-repo | `mono.repo.installed` | node | the control read `repo list` before any home existed; the member-record count took the projection ledger for a member record | `71b6bea9` (regress/w6) |
| onboarding | `onboarding.bootstrapped` | node | required the clone to hold exactly the source's units; the bootstrap also installs the manifest-declared unit | `540f94ed` (regress/w6) |
| sync-settles | `sync.settles.scaffold.tree.does.not.strand.baseline` | node | bare pass with no named assertion | `dd70748e` (regress/w6) |
| home-clone | `home.clone.toolchains.reprovisionable` | node | counted `cache/applied-shape.json` as toolchain content | `a1a89925` (regress/w6) |
| agentic-cache | `agentic.cache.mono.repo.build` | **product** | `home clone` did not re-anchor a mono-repo member's projection ledger, and then refused its own copy (`SOURCE_AGENT_HOME`) | `cf4a1681` |
| mono-repo | `mono.repo.bare.name.ambiguous` | node (fixture) | every home the graph drives wrote one shared agent directory, so another home's install re-pointed the flat link the node read | `5918a291` |
| artifact-dag | `lazy.clone.declares.without.building` | node | counted `cache/applied-shape.json` as a built cache tree | `b37b4c5b` |
| onboarding | `onboarding.projections.materialized` | node | compared a link target under `/private/var` with a root under `/var` and called it escaping | `a330d2e2` |
| home-clone | `home.clone.works.with.source.renamed` | node | read back the first row of `bindings list` and expected a particular unit there; that was directory order | `8d9019a5` |
| onboarding | `onboarding.wt.contract.lines` | node, exposed by host load | counted `wt`'s stderr slow-run notice as a second answer line | `f6371084` |
| home-integrity | `home.integrity.parent.survives.child.build` | node | bare pass with no named assertion | `5e7c89f8` |
| onboard | `onboard.completed` | environment | deploy-helm's `computeq` install imports a name opentelemetry-sdk 1.46.1 no longer exports | not fixed: DEF-MRC16-001 |

Notes on the calls:

- **The product fix.** A member's ledger is
  `installed/<repo>/<unit>.projections.json` (MRC-10). `home clone`, `bindings
  list` and the find-by-id that `unbind`, `rebind` and `project remove` use
  each listed
  `installed/*.projections.json` only. The clone therefore left a member's row
  naming the source home's agent directory and failed its own verification.
  All three now go through `BindingStore.ledgerFiles`, which lists both levels
  in path order. Unit case: `HomeCloneTest`, "a mono-repo member's ledger is
  re-anchored like any other".
- **The flat-name rule is per home.** `docs/mono-repo.md` (Names) says the unit
  installed first keeps the bare name where names are flat.
  `UnitLocator.flatNameHolder` decides it from one store's install records, so
  it says nothing about two homes writing one agent directory; that is the
  nearest-home-wins behaviour of child homes, which predates this epic. In the
  graph the project-is-the-repo home and the root home shared
  `env.prepared`'s agent directories. The fixture now gives every home other
  than the root home the agent directories beside its store, which is what a
  per-checkout home has. The assertion is unchanged and passes: within the
  root home, installing the twin does not re-point the first unit's link.
- **Listing order.** `ledgerFiles` sorts, so `bindings list` is now in ledger
  path order instead of directory order. One node depended on the old order.
- **Two assertions were narrowed, each for a stated reason.**
  `onboarding.projections.materialized` also accepts a link whose real path
  is inside the real checkout (the lexical test stays as the first test).
  `onboarding.wt.contract.lines` does not count one line of the exact shape of
  `wt`'s documented stderr notice. No assertion was deleted.
- **`cache/` checks.** Every graph source was searched for a node that asserts
  an absent or empty `cache/`. Two did (home-clone, fixed on `regress/w6`, and
  artifact-dag, fixed here). The agentic-cache nodes select `skill-script-*`
  entries by name and were not affected.

## Unit suite

`jbang RunTests.java` with `SKILL_MANAGER_SHARED_STORE` a scratch directory and
none of `SKILL_MANAGER_HOME`, `CLAUDE_HOME`, `CLAUDE_CONFIG_DIR`, `GEMINI_HOME`
exported, on `cf4a1681` (the only commit that changes `src/`): ALL PASSED, 190
suites, 2005 cases. New: 1 case in `HomeCloneTest`.

## The agentic-cache reading

`agentic-cache-reading.json` and `agentic-cache-reading.md` are the
`agentic-cache-reading/v1` documents `agentic.cache.reading.recorded` wrote in
run `20261207-232700` (commit `5e7c89f8`; `dirty: true` because this evidence
directory was not yet committed). Dedicated volume; largest idle spread in any
window 36 KiB; one-minute load average 10.7 to 13.3. The graph asserts no cost
threshold; these are readings.

A first complete run (`20261207-213909`) on the same volume kind, with the
unit suite running beside it at a load average of 36 to 43, gave the same
free-space deltas to within 100 KiB and wall times up to twice as long. The
numbers below are the second run's.

| Cost of standing up a worktree home from the project home | Free space | Wall time |
| --- | --- | --- |
| Baseline in the plan (epic base) | 67,988 to 68,044 KiB | 18.8 to 28.3 s |
| Default clone, every artifact built: home A | 68,024 KiB | 20.5 s |
| Default clone, every artifact built: home B | 67,928 KiB | 19.7 s |
| Second home, project layer `skill-script = "shared"` (shared-b) | 2,456 KiB | 13.1 s |
| First home under that description (shared-a; it fills the store) | 67,988 KiB | 13.5 s |
| Create under profile `cheap` | 148 KiB | 14.2 s |

- An undescribed home costs what it cost at the base: 67,185,754 private
  bytes per finished home, 67,108,864 of them skill-script environments.
- With the shared store the second home ran 0 install scripts and holds 0
  private skill-script bytes; all 67,108,864 measurable bytes of its `cache/`
  are backed by the store.
- uv-tools and npm in mode shared: the second home took both without an
  install. npm 0 private bytes (68,237 under profile `full`); uv-tools 25,563
  private bytes against 8,653 under `full`. Both trees are mostly files under
  the probe's 4,096-byte floor, and the node records these without judging
  them. The uv-tools figure is higher shared than private; it is reported as
  read.
- `cache apply` on an existing built home: skill-script private bytes 67,117,056
  as `full`, 0 after applying `cheap`, 0 after applying shared. Removing the
  home would free 67,571,712 bytes as `full`, 102,400 as `cheap`, 159,744 as
  shared.
- Cache description, clause (b): 5 layers exercised, 5 deciding as declared
  (creation, home, project, unit, default). The mono-repo layer is not
  exercised by that node: DEF-MRC16-002.

| Mono-repo build of one 32 MiB target (moon 2.6.8) | Runner said | Real builds | Free space | Wall time | Store bytes in the checkout |
| --- | --- | --- | --- | --- | --- |
| first home, store shared | miss | 1 | 33,012 KiB | 2.9 s | 0 |
| second worktree, store shared | hit | 0 | 24 KiB | 2.7 s | 0 |
| second worktree, store private | miss | 1 | 33,032 KiB | 2.9 s | 33,555,904 |

Shared minus private for the second worktree's build: -33,008 KiB. Wall time
does not separate the two at this target size. Provisioning the runner into
each second home is a separate 46,120 KiB (shared) and 46,128 KiB (private),
the same either way.

## Deferred

`results/epic-monorepo-cache/deferred/MRC-16.yaml`: DEF-MRC16-001 (`onboard`
red on an upstream release), DEF-MRC16-002 (the mono-repo layer in the layers
node), DEF-MRC16-003 (`home repair` does not examine member ledgers for the
orphaned-record finding), DEF-MRC16-004 (load sensitivity).
