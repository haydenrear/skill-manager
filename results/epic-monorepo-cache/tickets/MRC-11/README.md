# MRC-11 evidence

Ticket MRC-11 (#474) of epic `monorepo-cache` (#463), branch
`feature/mrc-11-cache-apply-report`, read after merging
`origin/epic/monorepo-cache` at `d9a09210` (merge commit `0ae48e12`, which
brought MRC-13; an earlier merge, `335562ab`, brought MRC-12). MRC-1 to MRC-10,
MRC-12 and MRC-13 are in the tree.

| File | Command | Result |
| --- | --- | --- |
| `unit-suite.txt` | `jbang RunTests.java` (CLAUDE_HOME, CLAUDE_CONFIG_DIR, GEMINI_HOME and SKILL_MANAGER_HOME not exported; SKILL_MANAGER_SHARED_STORE set to an empty scratch directory) | ALL PASSED: 189 suites, 1992 cases, 0 failed, exit 0. New: `CacheApplyReportTest` 19; `SharedUvNpmStoreTest` 22 -> 24 |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` | clause (c): 0 of 30 families, 0 of 95 command paths; exit 0 |

Paths in `unit-suite.txt` that held the operator's home directory are written
`$HOME`. Nothing else was changed.

The plugin half (`skt status` cache line, `skt ticket sweep` home size) is
haydenrear/tla-spec-dev-plugin#308: `uv run --with pytest --with pyyaml python
-m pytest skills/skt/tests`, 655 passed, 3 skipped.

## Local signal against the expected effect

- **GOAL-worktree-home-costs-less, `jbang RunTests.java`**: moved as expected,
  as far as a unit suite reads it, and this time with bytes. On this machine
  (macOS, APFS) `CacheApplyReportTest` measures, through the product's own
  instrument, that a 512 KiB skill-script tree is all this home's before
  `cache apply` to `shared` and under a quarter of that after ("private ->
  shared: the home's own tree becomes the entry, and the home shares it"), and
  that a copy-on-write clone reads 0 private bytes where a byte copy reads its
  full length ("the probe: ..."). Those are fixture sizes, not a home's: the
  goal's metric is read by the `agentic-cache` graph, which was not run.

## Not run here

No test graph, no TLC and no spec-unit command (`validation.when: step`). The
new node `agentic.cache.apply.report` and the changed
`agentic.cache.reading.recorded` and `AgenticCacheSupport.populated` were
compiled with `jbang build` after the merge and have not been executed. No
`cache apply` was run against a real home, and none against a real uv or npm:
those two classes are driven with MRC-9's stand-in installers.
`home close-out` was not run (the dispatch forbids it on any real home).
