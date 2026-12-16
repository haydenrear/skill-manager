# Catalog coverage: every finding read, and where it went

Hand-maintained beside `cases.yaml`. Every finding in the four sources below has exactly one row:
either the catalog case(s) it seeded, or `not a worktree case: <reason>`. Nothing is dropped.
`wta/tests/test_catalog.py` reads the sources and this file and fails when a finding has no row,
a row names an unknown case, or a case's `seeded_by` and this map disagree.

Totals: 154 findings read; 24 map to one or more cases; 130 are not worktree cases (13 of them
because the case they seeded was retired by MRC-49 and deleted by MRC-50).
Plus 17 git rough edges, each mapped below; 5 of them seeded only cases MRC-49 retired.

A finding counts as a worktree case when it is about a checkout, a worktree, a ref, a record of a
checkout, or whether a home (or a checkout in it) can be removed. Cache trees, the shared artifact
store, agent projection, plugin enablement, the build runner, wording, and instrument/process
defects are not; their reason says which.

## manual-acceptance (pass 1)

Source: `results/epic-monorepo-cache/manual-acceptance/findings.yaml` (14 findings).

| finding | title | maps to |
| --- | --- | --- |
| `MAN-1` | a cloned home keeps a skill-script tool's wrapper while leaving its tree out, and nothing rebuilds it | not a worktree case: cache class: a skill-script tree left out of a clone and not rebuilt; no checkout involved |
| `MAN-2` | cache apply deletes or overwrites a hand-edited bin/cli entry point without proof and without keeping it aside | not a worktree case: cache apply reshaping a generated bin/cli entry point; the home-removal analogue is WTA-HOME-TREE-EDITED |
| `MAN-3` | in a child home holding mono-repo worktrees, the cache description says repos private while the holding is... | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-REC-HOLDING-DISAGREES |
| `MAN-4` | case-1 project resolve records the mono-repo but does not project its member; the member appears only after... | not a worktree case: agent projection of a mono-repo member at project resolve; the checkout is untouched |
| `MAN-5` | the remedy printed for a link-held mono-repo does not work | `WTA-LINK-READ-ONLY` |
| `MAN-6` | home clone to a directory whose name extends the source home's name fails verification | `WTA-PATH-SIBLING-PREFIX` |
| `MAN-7` | skt moon and skt build refuse without a home CLI pin, and the fix they print names an option that does not... | not a worktree case: skt's home CLI pin and its printed option (plugin) |
| `MAN-8` | after the parent home moves, the first cache apply in a link child fails on uv-tools and npm; the second su... | not a worktree case: cache apply class order (pm before uv-tools/npm) |
| `MAN-9` | home clone's per-class summary contradicts itself for repos | not a worktree case: wording of home clone's per-class summary |
| `MAN-10` | case-1 repo publish lists thousands of home files as changed paths outside the members, burying the real stray | `WTA-PUBLISH-STRAY-PATHS`, `WTA-OPERATOR-CHECKOUT` |
| `MAN-11` | refresh-plugins run with user-scope agent variables exported enables every home's plugin copy at user scope... | not a worktree case: plugin enablement written at user scope |
| `MAN-12` | an install killed mid-way leaves the unit recorded, half provisioned and unprojected; rerunning install ref... | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-OP-INTERRUPTED |
| `MAN-13` | docs say a project that is a mono-repo declares nothing, but project resolve requires skill-project.toml | not a worktree case: documentation (skill-project.toml requirement) |
| `MAN-14` | docs and skt help say the full profile builds everything in the new home; it builds nothing | not a worktree case: documentation of cache profiles |

## manual-acceptance-2 (pass 2)

Source: `results/epic-monorepo-cache/manual-acceptance-2/findings.yaml` (18 findings).

| finding | title | maps to |
| --- | --- | --- |
| `MAN2-1` | removing a primary clone destroys a git stash: the stash pathspec matches nothing | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-STASH |
| `MAN2-2` | a private-clone child's custody reads HEAD only: commits on another branch and stashes are deleted by repo... | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-UNPUSHED-BRANCH, WTA-WORK-STASH, WTA-ADOPT-FULL-CLONE |
| `MAN2-3` | the primary clone is removed while a moved child home still uses it as its object store | `WTA-WT-MOVED`, `WTA-STORE-HAS-DEPENDENTS` |
| `MAN2-4` | home close-out says a home holds nothing removing it would destroy while its cache trees hold hand edits; s... | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-HOME-TREE-EDITED |
| `MAN2-5` | repo publish refuses a change that is one new file in a nested member directory | `WTA-PUBLISH-PATHS-NOT-STAGED` |
| `MAN2-6` | a unit installed alone under a member's name cannot be addressed at all | `WTA-NAME-AMBIGUOUS` |
| `MAN2-7` | cache describe lists repos in apply_needed and says run cache apply for a link-held repository whose parent... | `WTA-PARENT-GONE` |
| `MAN2-8` | skt status prints `applied <mode> (every class)` from five classes, while units and repos differ | not a worktree case: skt status cache-line rendering |
| `MAN2-9` | skt status names the operator root as the parent of any project-tier home, including one cloned from anothe... | not a worktree case: skt's parent-home resolution for publish (descent record vs tier convention) |
| `MAN2-10` | after the shared store moves, cache report says each entry is gone while the store summary lists them live | not a worktree case: shared artifact store location recorded as an absolute path |
| `MAN2-11` | lazy -> none leaves a cold shim whose printed build is refused; link -> none removes the entry | not a worktree case: cache apply entry points on lazy -> none |
| `MAN2-12` | the keep-private remedy does not rebuild, and build --force in private mode overwrites the edit it protected | not a worktree case: cache apply keep-private remedy and build --force over a cache tree |
| `MAN2-13` | 'builds on demand' survives in cache apply and home clone --help after DF-01 removed it from the docs | not a worktree case: wording ("builds on demand") |
| `MAN2-14` | sync <repo> merges a checkout that holds unpushed commits without --merge | `WTA-SYNC-NEEDS-MERGE` |
| `MAN2-15` | npm link -> private drops the mono-repo's build runner | not a worktree case: npm cache class drops the build runner |
| `MAN2-16` | after build --stale installs the runner, skt status still says moon NOT provisioned | not a worktree case: derived data refresh after build / skt status runner line |
| `MAN2-17` | a store entry edited by hand is materialized into new homes with no check | not a worktree case: shared artifact store entry integrity (no digest) |
| `MAN2-18` | with user-scope agent variables, sync in a non-root home still projects skills and MCP entries into the use... | not a worktree case: agent projection into user scope on sync |

## manual-acceptance-3 (pass 3)

Source: `results/epic-monorepo-cache/manual-acceptance-3/findings.yaml` (17 findings).

| finding | title | maps to |
| --- | --- | --- |
| `MAN3-1` | a loose ref git cannot read is skipped silently; uninstall deletes the primary with the only copy of that b... | `WTA-REF-UNREADABLE` |
| `MAN3-2` | repo release of one worktree home prunes a moved sibling worktree; the primary is then removed with the mov... | `WTA-WT-MOVED`, `WTA-WT-MISSING`, `WTA-PRUNE-SIBLING-KEPT`, `WTA-WT-ORPHANED`, `WTA-STORE-HAS-DEPENDENTS` |
| `MAN3-3` | with an unparsable mono-repo record, home close-out is green over a private clone holding an unpushed commit | `WTA-REC-UNREADABLE` |
| `MAN3-4` | a plain sync records an unpushed authored commit as the baseline; the next pinned sync discards it | `WTA-SYNC-PIN-DISCARDS-COMMITS` |
| `MAN3-5` | close-out is green and sweep deletes an operator's own files in a ticket home outside trees and units | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-HOME-OPERATOR-FILE |
| `MAN3-6` | a commit held only by a non-HEAD branch reflog is not counted; the primary would be removed | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-REFLOG-ONLY |
| `MAN3-7` | a mono-repo member plugin whose plugin.json cannot be read is pruned and released (#481-1 fixed for plugins... | not a worktree case: plugin enablement reading a member's plugin.json |
| `MAN3-8` | uninstalling a mono-repo leaves its member plugin in the marketplace and the codex enablements in place | not a worktree case: plugin marketplace and codex enablement after a mono-repo uninstall |
| `MAN3-9` | cache report says 'run cache apply' for a link-held repository whose parent is gone; apply has nothing to do | `WTA-PARENT-GONE` |
| `MAN3-10` | skt status says the description and applied shape DIFFER in a cheap home whose parent moved; they agree | `WTA-PARENT-GONE` |
| `MAN3-11` | a codex table the operator wrote without an enabled key is recorded with prior true; the release writes ena... | not a worktree case: codex enablement release writes enabled = true |
| `MAN3-12` | a refused subpath sync prints the ambiguous bare name as its remedy | `WTA-NAME-AMBIGUOUS` |
| `MAN3-13` | after -> none keeps an edited entry point aside, home verify fails for good and its remedy is refused | not a worktree case: home verify reads a kept-aside cache entry point as incomplete provisioning |
| `MAN3-14` | a commit held only by HEAD's reflog blocks close-out, and the remedy names no command that clears it | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-REFLOG-ONLY |
| `MAN3-15` | repo show prints 'commit - (detached)' when HEAD cannot be read | `WTA-REF-UNREADABLE` |
| `MAN3-16` | install in a non-root home with user-scope agent variables prints three ✗ agents lines and exits 0; sync ex... | not a worktree case: agent-projection guard: install exit code |
| `MAN3-17` | the cold-shim header still says the home builds artifacts on demand | not a worktree case: wording (cold-shim header) |

## attribution.yaml

Source: `results/epic-monorepo-cache/attribution/attribution.yaml` (105 findings).

| finding | title | maps to |
| --- | --- | --- |
| `REVIEW-5af03vkn-1` | a deferred cache class returns SKIPPED before the moved-pin check, so a moved pin is recorded over the old... | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-5af03vkn-2` | home clone drops any link at a class-tree path of the source, declared or not, without a word | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-5af03vkn-3` | home clone --cache-profile cheap is recorded for a copy that has no parent | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-1` | shared-store materialize deletes each old output before moving the new one in; a failure part way leaves a... | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-2` | text re-anchoring is a raw substring replace with no path boundary, so a sibling directory's path is rewritten | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-3` | text files over 8 MiB are copied without re-anchoring and without a check | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-4` | a private re-run that fails over a materialized tree leaves a claim on the store entry | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-5` | the store key is computed over the live unit root, which the build then writes into (*.egg-info), so the ke... | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-vuyxxvcc-6` | materialize removes whatever stands at an output path, including content this home did not materialize | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-8iw2_xqs-1` | the store-removal effect can delete a mono-repo's whole checkout; the guard is only in the commands | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-UNPUSHED-BRANCH, WTA-WORK-UNCOMMITTED |
| `REVIEW-8iw2_xqs-2` | a member plugin that does not hold its flat name is registered with a harness under that name | not a worktree case: agent projection or its ledger, not a git checkout |
| `REVIEW-8iw2_xqs-3` | a member install that fails is rolled back only in part: records, checkout and git worktree stay | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-OP-STEP-FAILED |
| `REVIEW-xbkjpfvl-1` | REFUTED: shared npm prunes a package's dependencies | not a worktree case: refuted: not a defect |
| `REVIEW-xbkjpfvl-2` | a shared skill-script build reads the building home's tools/, and the entry's key does not cover what it read | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-be7kuo4r-1` | a checkout that is not a readable git repository passes every custody check and is deleted | `WTA-REPO-UNREADABLE` |
| `REVIEW-be7kuo4r-2` | custody counts tracked and untracked files only; an ignored file somebody wrote is deleted with the worktree | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-IGNORED-FILE |
| `REVIEW-be7kuo4r-3` | a member that cannot be unprojected is skipped and the repository's records are dropped anyway | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-OP-STEP-FAILED |
| `REVIEW-be7kuo4r-4` | home sync --to <project> merges into the developer's own PROJECT checkout | `WTA-OPERATOR-CHECKOUT` |
| `REVIEW-be7kuo4r-5` | a home that links a mono-repo leaves no record, so the primary clone can be removed under it | `WTA-STORE-HAS-DEPENDENTS` |
| `REVIEW-be7kuo4r-6` | a PROJECT-held repository is restated while sync resolves its targets, outside the program and its rollback | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-OP-STEP-FAILED, WTA-REC-BASELINE-UNPUBLISHED |
| `REVIEW-be7kuo4r-7` | publish commits and restates every member record before the push; a rejected push leaves records naming an... | `WTA-PUBLISH-PUSH-REJECTED` |
| `REVIEW-be7kuo4r-8` | after a manifest refusal the record is rewritten to the old commit while the checkout stays at the new one | `WTA-SYNC-MANIFEST-REFUSED` |
| `REVIEW-hkhc5v67-1` | repo provision --cache link writes link into a home that has no parent | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-hkhc5v67-2` | --fix writes the workspace file before it checks the result, and inserts at the wrong indent | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-hkhc5v67-3` | one cli-lock row for the runner although each mono-repo pins its own version | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-hkhc5v67-4` | runner steps run after a failed or rolled-back build program | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-hkhc5v67-5` | placing the runner store discards a checkout entry that differs from the store's copy, on a name match | `WTA-CHECKOUT-PATH-OCCUPIED` |
| `REVIEW-hkhc5v67-6` | every artifact list, repo show and repo env spawns the runner (5 spawns where 1); a hanging runner hangs a... | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-hkhc5v67-7` | the build nodes pass when provisioning fails with any of about 17 network-looking strings | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REVIEW-lrn0efki-1` | cache apply removes a tree when the parent's differs, on a matching lock fingerprint alone | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-lrn0efki-2` | a file added inside a claimed skill-script tree is not seen as unattributed, and goes with the tree | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-lrn0efki-3` | private -> shared publishes a locally modified tree into the shared store under the install's key | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-lrn0efki-4` | a materialized copy of an older store entry is called in sync on a slot-name match | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-lrn0efki-5` | the transaction commit runs outside the rollback, so a failed discard undoes or misreports an applied class | not a worktree case: cache class / shared artifact store, not a git checkout |
| `REVIEW-lrn0efki-6` | REFUTED: cache apply is classed READ although it writes | not a worktree case: refuted: not a defect |
| `REVIEW-ua6s9qh9-1` | home verify excuses the whole derived file once it names the parent's clone, so any other leak in it passes | not a worktree case: mono-repo derived data or home verify, not checkout custody |
| `REVIEW-ua6s9qh9-2` | every checkout move now spawns the pinned runner to rewrite the derived file | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `REVIEW-ua6s9qh9-3` | mono.repo.skt.status passes without running skt status when the plugin is absent | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REVIEW-ua6s9qh9-4` | [agent] paths are checked lexically; a link out of the checkout passes and is shown | `WTA-PATH-ESCAPES-CHECKOUT` |
| `REVIEW-gxejvsc8-1` | home repair's orphaned-record check lists only installed/*.projections.json, not a mono-repo member's ledger | not a worktree case: agent projection or its ledger, not a git checkout |
| `REVIEW-gxejvsc8-2` | the graph fixture derives agent directories from the store's parent, so a home directly under the operator'... | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REVIEW-gxejvsc8-3` | BindingStore.ledgerFiles swallows every IOException; the clone's 'could not list' warning is gone | not a worktree case: agent projection or its ledger, not a git checkout |
| `REVIEW-gxejvsc8-4` | the mono.repo.installed control now passes on any not_a_home refusal, including a misconfigured home | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-1-1` | mono.repo.installed control read `repo list` on a directory that was not yet a home | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-1-2` | mono.repo.installed counted the projection ledger as a member record | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-2` | every home the mono-repo graph drives wrote one shared agent directory, so another home's install re-pointe... | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-3` | home clone did not re-anchor a mono-repo member's projection ledger, then refused its own copy (SOURCE_AGEN... | not a worktree case: agent projection or its ledger, not a git checkout |
| `REGRESS-early-w3-1-2` | onboarding.bootstrapped required the clone to hold exactly the source's units; bootstrap-home.sh now instal... | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-early-w3-1-3` | sync.settles.scaffold.tree.does.not.strand.baseline returned a bare pass, which the SDK now refuses | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `MRC16-HOME-INTEGRITY-BARE-PASS` | home.integrity.parent.survives.child.build returned a bare pass (same family as the row above) | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-8` | home.clone.toolchains.reprovisionable counted cache/applied-shape.json as toolchain content | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-9` | lazy.clone.declares.without.building counted cache/applied-shape.json as a built cache tree | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-5` | onboarding.projections.materialized compared a link target under /private/var with a root under /var | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `MRC16-BINDINGS-ORDER` | home.clone.works.with.source.renamed read the first row of `bindings list`, which was directory order | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `MRC16-WT-SLOW-NOTICE` | onboarding.wt.contract.lines counted wt's stderr slow-run notice as a second answer line | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `DEF-MRC16-001` | onboard graph red: deploy-helm's computeq install imports a name opentelemetry-sdk 1.46 removed | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `DEF-EPIC-005` | *.global.home.untouched reads the operator's real ~/.claude, which a live agent session moves | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `DEF-MRC16-004` | several graph nodes are sensitive to host load | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `MRC17-G1` | a pruned tree kept its install record (the tree-records MRC-17 added for cache apply) | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC17-G2` | home clone refused a copy when the shared store stands inside the source home: the derived file's mention o... | not a worktree case: cache class / shared artifact store, not a git checkout |
| `DEF-MRC18-001` | a toolchain download has no timeout; a stalled connection held `repo provision` for the node's 900 s, twice | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `MRC17-VOLUME-FULL` | a mono-repo run in MRC-17 lost its verdict: the host volume filled after fifteen nodes had passed | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `REGRESS-w6-2-E1` | the regression agent claimed sync-settles passed; its reports say needs_full_run | not a worktree case: epic process, ledger or agent tooling |
| `CI-UNIT-REFUSAL-ORDER` | shared-store refusal named the first offending file the directory walk reached; APFS and ext4 walk in diffe... | not a worktree case: CI or unit-test instrument defect |
| `CI-UNIT-T1` | MonoRepoSyncPublishTest asked the bare remote for skill/T-1-acme; the branch pushed is skill/t-1-acme | not a worktree case: CI or unit-test instrument defect |
| `CI-UNIT-T2` | the same, skill/T-2-acme | not a worktree case: CI or unit-test instrument defect |
| `CI-UNIT-T19` | the same pattern copied into a new MRC-17 case, skill/T-19-acme | not a worktree case: CI or unit-test instrument defect |
| `DEF-EPIC-001` | every graph job of every PR failed at :validationPlanGraph: the pinned public test-graph SDK has no upper b... | not a worktree case: CI or unit-test instrument defect |
| `CI-MAVEN-THROTTLE` | unit job died resolving org.slf4j:slf4j-api from Maven Central before any test ran | not a worktree case: CI or unit-test instrument defect |
| `CI-SKT-STATUS-NOT-RUN` | mono.repo.skt.status failed NOT RUN on the runner: a runner has no project home, so no plugin to run skt from | not a worktree case: CI or unit-test instrument defect |
| `CI-MOON-BASE` | mono.repo.build.first.home built nothing under CI=true: moon diffs against the PR's base branch, which the... | not a worktree case: CI or unit-test instrument defect |
| `CI-NODE-ORDER` | mono.repo.skt.status was registered ahead of the build nodes, so its failure hid theirs | not a worktree case: CI or unit-test instrument defect |
| `CI-LINT-TITLE` | Lint PR title fails on every ticket PR: an 'MRC-n:' title has no release type | not a worktree case: CI or unit-test instrument defect |
| `GOAL-UV-TOOLS-PROBE-ORDER` | agentic.cache.shared.uv.npm probed the second home's bytes after running the tool, and the first home's bef... | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `DEF-MRC15-004a` | deferred/MRC-14.yaml was not valid YAML (a summary starting with a backtick) | not a worktree case: epic process, ledger or agent tooling |
| `DEF-MRC15-004b` | deferred/MRC-16.yaml was not valid YAML (same cause) | not a worktree case: epic process, ledger or agent tooling |
| `BACKLOG-AS-COMMENTS` | backlog.yaml says findings: [] and carries its five epic findings as comments | not a worktree case: epic process, ledger or agent tooling |
| `PR-BODY-CLAIMS` | the epic PR's body said 2,050 cases 0 failed (a local run) while CI read 4 failed, and 'disk met' while uv-... | not a worktree case: epic process, ledger or agent tooling |
| `NO-CLOSE-RECEIPTS` | no specs/tickets/MRC-n workspace was scaffolded, so close_tickets.py finds 0 close receipts for 17 tickets | not a worktree case: epic process, ledger or agent tooling |
| `LEDGER-NOT-WHERE-GATE-READS` | deferred ledgers live under results/, the disposition gate reads specs/desired_program_model/deferred_findi... | not a worktree case: epic process, ledger or agent tooling |
| `DEF-MRC1-001` | MC_program_promotion.cfg gives TLC no verdict in 1,800 s | not a worktree case: TLA+ model checking instrument |
| `DEF-MRC2-001` | TLC throws ArrayIndexOutOfBoundsException on GitHistoryInternal_probe_reach.cfg under -continue | not a worktree case: TLA+ model checking instrument |
| `MRC-5-DF-01` | home clone wrote lazy_artifacts into every copy, so the home layer always decided five classes and the proj... | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC-5-DF-02` | the tier default of lazy_artifacts was not a description layer; two readers ignored the description | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC-8-DF-01` | cache describe reported pm lazy beside a populated pm/ | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC-8-DF-02` | nothing recorded that a class was shaped as a link, so a link stayed 'declared' by coincidence | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC-9-DF-03` | the shared store copied a text file over 8 MiB without reading it | not a worktree case: cache class / shared artifact store, not a git checkout |
| `MRC-9-DF-02` | a uv tool built into the store gets uv's long-path entry script | not a worktree case: cache class / shared artifact store, not a git checkout |
| `DEF-MRC12-002` | the primary clone's 'a home links to it' refusal sees only homes the child-home registry can reach | `WTA-STORE-HAS-DEPENDENTS` |
| `DEF-MRC16-003` | home repair does not examine a mono-repo member's projection ledger | not a worktree case: agent projection or its ledger, not a git checkout |
| `DEF-MRC10-001` | two members with one bare name projected to one agent directory; the later install replaced the earlier lin... | not a worktree case: agent projection or its ledger, not a git checkout |
| `DEF-MRC6-001` | install github:owner/repo#ref put the fragment into the clone URL | not a worktree case: coordinate parsing (fragment in clone URL) before any git operation |
| `DEF-MRC14-004` | home verify walks cache/, so a child's derived file naming its parent's clone failed the clone | not a worktree case: mono-repo derived data or home verify, not checkout custody |
| `MRC14-WALK-2` | after `repo provision` the derived file still said the runner was not provisioned | not a worktree case: mono-repo derived data or home verify, not checkout custody |
| `DEF-MRC3-002` | `skill-manager install` into a scratch home starts a gateway nothing stops; it outlives the graph run | not a worktree case: gateway process lifetime after install |
| `DEF-MRC3-003` | the goal's metric, a df -k delta, cannot be read on the host volume while other graphs run | not a worktree case: epic process, ledger or agent tooling |
| `DEF-MRC3-001` | build.gradle.kts opened with a stale graph count | not a worktree case: test-graph node, fixture or host defect (instrument, not product) |
| `DEF-EPIC-003-ASIDE` | home clone logged 'could not re-anchor ... BindingSource PROJECT: not one of [...]' for two ledgers | not a worktree case: agent projection or its ledger, not a git checkout |
| `MRC-4-DF-04` | both hook scripts read the session id from $CLAUDE_SESSION_ID, which the agent does not set; every log line... | not a worktree case: session hook scripts (session id) |
| `PLUGIN-SKT-MOON-CWD` | skt moon did not keep the working directory for moon's ~ scope | not a worktree case: mono-repo build runner (moon) provisioning or cost, not checkout custody |
| `SKT-TICKET-LIST-EPIC` | `skt ticket list --epic monorepo-cache` excludes all 20 worktrees as not part of the epic | not a worktree case: skt's epic filter over ticket metadata; reads no git state the engine owns |
| `SKT-CLOSEOUT-DRAFT-ISSUE` | a new close-out draft starts with issue set while the plan does not merge, so the first rehearsal is BLOCKED | not a worktree case: epic process, ledger or agent tooling |
| `SKT-REVIEW-LARGE-DIFF` | `skt agent run review` on the whole-epic diff (9.4 MB by the epic agent's account) failed before a session... | not a worktree case: epic process, ledger or agent tooling |
| `SKT-REGRESS-STOPS` | the regression agent stops every graph at its first escalation | not a worktree case: epic process, ledger or agent tooling |
| `SKT-REGRESS-INTRODUCED-BY` | the regression agent's introduced_by was null on 11 of its 14 rows and its origin wrong on one | not a worktree case: epic process, ledger or agent tooling |

## git's own worktree rough edges (MRC-26 slice)

| edge | maps to |
| --- | --- |
| `git:moved-worktree-dir` | `WTA-WT-MOVED` |
| `git:deleted-worktree-dir` | `WTA-WT-MISSING` |
| `git:prune` | `WTA-PRUNE-SIBLING-KEPT` |
| `git:locked` | `WTA-WT-LOCKED` |
| `git:relative-gitdir` | `WTA-WT-RELATIVE-GITDIR`, `WTA-GIT-TOO-OLD` |
| `git:branch-checked-out-twice` | `WTA-WT-BRANCH-CHECKED-OUT` |
| `git:per-worktree-config` | `WTA-WT-PER-WORKTREE-CONFIG` |
| `git:sparse-checkout` | `WTA-WT-SPARSE` |
| `git:submodules` | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WT-SUBMODULE, WTA-WORK-NESTED-REPO |
| `git:untracked-operator-files` | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-UNTRACKED-FILE |
| `git:ignored-operator-files` | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-IGNORED-FILE |
| `git:reflog-only-commits` | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-REFLOG-ONLY |
| `git:stash` | not a worktree case: retired by MRC-49 (announce-then-delete: wta no longer judges work); it seeded WTA-WORK-STASH |
| `git:unreadable-ref` | `WTA-REF-UNREADABLE` |
| `git:corrupt-record` | `WTA-REC-UNREADABLE` |
| `git:interrupted-operation` | `WTA-GIT-OP-IN-PROGRESS` |
| `git:concurrent-writer` | `WTA-STORE-BUSY` |

## Design sources

Cases seeded only by the engine's design (`definitions.worktree_engine`, MRC-31 adopt) carry `design:worktree_engine`: `WTA-ADOPT-COPIED-UNIT`, `WTA-ADOPT-NO-PROVENANCE`, `WTA-ADOPT-COMMIT-UNKNOWN` (and, beside its finding, `WTA-ADOPT-FULL-CLONE`).


MRC-31 added two adopt refusals under `design:worktree_engine`: `WTA-ADOPT-REMOTE-MISMATCH` (the
clone or provenance is another repository than the store's) and `WTA-ADOPT-CANNOT-CARRY` (git state a
linked worktree cannot hold: absorbed submodule git dirs, alternates, an incomplete shallow history,
the store's own checkout, a worktree of another repository, a copy of a live worktree). It also added
`adopt` to the operations of `WTA-REF-UNREADABLE`, `WTA-STORE-HAS-DEPENDENTS`,
`WTA-GIT-OP-IN-PROGRESS` and `WTA-NOT-INSTALLED`, which adopt meets.

MRC-30 (revision 9) added three more under `design:worktree_engine`:

- `WTA-NOT-INSTALLED` -- an unknown home, checkout or store, said only once every read succeeded (the
  model's id of the same name, until then uncatalogued in `WorktreeEngine.UncatalogedCases`);
- `WTA-USAGE-INVALID` -- a command line the engine does not accept, so that outcome is a case too;
- `WTA-GIT-QUERY-FAILED` now carries `design:worktree_engine` instead of `MAN3-1`. MAN3-1 is an
  unreadable ref, which is `WTA-REF-UNREADABLE` alone; the overlap the step-1 review found (H7) is
  resolved by giving every unreadable ref to REF-UNREADABLE and every other failed git query to
  GIT-QUERY-FAILED.

The review's two other overlaps are resolved in the cases' own text: `WTA-WT-MISSING` is the refusal
about the registration an operation targets and `WTA-PRUNE-SIBLING-KEPT` the warning about the ones
it does not; `WTA-SYNC-PIN-DISCARDS-COMMITS` is sync's one case for commits HEAD carries, and
`WTA-WORK-UNPUSHED-BRANCH` / `WTA-WORK-DETACHED-COMMITS` belong to the removal operations.
