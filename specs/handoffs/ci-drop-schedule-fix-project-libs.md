# Handoff: drop the CI schedule, fix the nightly `project-libs` red (#461)

Branch `ci/drop-schedule-fix-project-libs`. The PR links #461 and is NOT merged — the owner merges.

## Attribution (done before any fix)

`test-graph: project-libs` in run 46282232974 failed at `:validationPlanGraph`:
`describe failed for EnvPrepared.java (exit=1)`. **Not a code defect, and not specific to project-libs.**

- The job's own `Inspect JBang cache + Maven Central reachability` step recorded Maven Central
  answering **HTTP 429** to that runner. All 26 other graph jobs in the run got **200** and passed.
- `~/.m2/repository` was absent: `Cache JBang` cached only `~/.jbang`, and jbang resolves `//DEPS`
  into `~/.m2/repository`. So every job resolved the SDK's otel/jackson deps cold.
- The same describe failure hit smoke (46163185354), plugin-smoke and cli-pin (45245639703), and
  project-resolve (46041165435), each with a 429 in its probe. The home-clone reds in 46041165435 and
  45462999701 are a different failure (`home.clone.works.with.source.renamed`, Central 200). They are
  not part of this fix.
- The gateway venv warning in the issue is a red herring: `uv sync` succeeded in that job.
- Reproduced locally: cold `JBANG_DIR`/`JBANG_REPO` against a mirror answering 429 → describe exits 1
  with `Could not read artifact descriptor for io.opentelemetry:opentelemetry-sdk-extension-autoconfigure:jar:1.62.0`.
  The same cold repo resolves once the mirror stops throttling, so a 429 leaves no `.lastUpdated` poisoning.
  (macOS note: Java ignores `$HOME`; isolate with `JBANG_DIR`, `JBANG_REPO`, `-Duser.home`.)

## Changes

1. `ci.yml`: `schedule:` removed. Release tags were not used instead, because release-please pushes
   them with GITHUB_TOKEN, which triggers no workflow.
2. `ci.yml`: `Cache JBang` now also caches `~/.m2/repository`.
3. `.github/scripts/jbang-prefetch.sh`, a new step before `Plan graph`. It runs `jbang build` on
   EnvPrepared.java (the SDK deps) and SkillManager.java (the CLI deps), with backoff
   20/40/80/160s. When attempts run out, it fails with a named 429 error. It only fetches; no graph,
   node or assertion changed. Tested locally: it absorbed a 90s throttle window (2 failed attempts,
   then resolved), and the exhaustion path ends in the named error.
4. `select-graph-set.py`: a new `touched` scope, used for `pull_request`. It selects the graphs whose
   node files, followed transitively through `//SOURCES`, appear in the PR's diff. Empty selection →
   the matrix and `graph-count` are skipped. Push stays suspended.
5. CLAUDE.md "What CI runs" updated.

## Open for the owner

- Re-enabling graphs on PRs (touched only) partly reverses the 2026-08-16 suspension. #461 asked for
  it ("make sure the graph runs on the PR path that touches its sources").
- `src/` changes select no graph. If the owner wants production-code PRs to carry graph signal,
  that is a separate decision (e.g. touched ∪ core when `src/` changes).
- This PR edits no graph source, so its own PR run selects zero graphs. project-libs is shown green
  by a `workflow_dispatch` (`graph_set: full`) on the branch; see the PR body for the run id.
