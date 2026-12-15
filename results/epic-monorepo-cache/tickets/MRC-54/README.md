# MRC-54 evidence: clients (step-2f R2F-C1..C5, DEF-MRC52-002)

Base: skill-manager 7aef48d0 (epic tip), plugin ece7d54d (origin/epic/monorepo-cache).

| Finding | Fix | Test (fails on base, passes after) |
| --- | --- | --- |
| R2F-C1 | plugin `skt/wta.py`: status collects every announced deletion row (`deletion_rows`, `_Probe.deletes`, `_deletion_block`); "nothing a close-out would delete" only when every set is empty | `skills/skt/tests/test_wta_clients_2f.py::test_r2f_c1_*` (real engine: home with no present checkout) |
| R2F-C2 | Java `WtaArgs.confirms` in `WtaClient.protocolProblem`; skt `resolve_option`/`_confirms` | `WtaClients2fTest` "R2F-C2" x2 (one real engine); `test_r2f_c2_*` |
| R2F-C3 | Java `WtaArgs.withoutConfirm` in `WtaCaseRendering.confirmCommand`; skt `confirm_command` per-verb resolution | `WtaClients2fTest` "R2F-C3" x2 (one runs the printed confirm on the real engine); `test_r2f_c3_*` |
| R2F-C4 | Java guard moved into `WtaClient.run` (`refuseOlderEngine`), so `WtaEffects.run`/RunWta refuses; skt `older_engine` in `run_json` | `WtaClients2fTest` "R2F-C4" (RunWta, victim intact, FAILED, exit 21); `test_r2f_c4_*` |
| R2F-C5 | Java `WtaAnnouncement.parse`, skt `announcement_of`: a kind that is not a list (null included) is DISAGREES | `WtaClients2fTest` "R2F-C5"; `test_r2f_c5_*` |
| DEF-MRC52-002 | `git-issue-workflow/SKILL.md:148` and both `w-skt-closeout-*` cases say `skt ticket closeout`; briefs regenerated | `regen_closeout_briefs.py --check` exit 0 (`skt-tests.txt`) |

Files:
- `red-before/` -- the new tests on the base code (Java: 6/6 R2F tests FAIL; skt: 23 failed) and after (all pass).
- `repros-after/` -- the step-2f repros re-run against this branch (engine = this worktree's wta, plugin = this branch). R2F-C1..C5 exit 0. DEF-MRC52-002 prints nothing (no old spelling, --check 0); its exit 1 is the repro's own last line (DEF-MRC54-001).
- `runtests.txt` -- `jbang RunTests.java`.
- `skt-tests.txt` -- the full plugin skt suite with `SKT_WTA=<worktree>/wta`, the regen check, and the local signal.

C2/C3 are belt and braces: the real-engine tests accept either engine (abbreviations accepted -> ok and deleted / a working confirm; refused after MRC-53 -> refused, nothing deleted, no confirm printed), never DISAGREES.

## Reconciled with MRC-53 (epic tip caf43783)

The branch was rebased onto caf43783 with no conflict.

**What MRC-53 changed, and what this branch does about it:**

- **WTA-HOME-NESTED (refusal, 20), one case per thing found.**
  - Both clients read it with no DISAGREES and render each case in words: id, title, subject, detail and remedy, with "nothing was deleted".
    - Java: `WtaCaseRendering.refusal`, printed by `WtaCommand.render`. RunWta carries one `WtaCaseMet` per subject, and `ConsoleProgramRenderer` prints each.
    - skt: `refusal_lines` in the passthrough. Status lists each as a named case, with information "not known".
  - Real-engine tests use R2F-E1's layout, home C inside home P's checkout:
    - plugin `test_mrc53_nested_*`: status, `skt close-out --home`, `skt wta close-out --home`, `skt wta close-out --worktree` and `skt wta remove --checkout`;
    - Java "MRC-53: a nested home refuses ...": close-out --home and --worktree, plus remove and release, through `WtaCommand.render` and RunWta.
  - Every one of them is refused, exit 20, deletes nothing, and prints no confirm command.
- **Kept "home" entries are gone.**
  - MRC-52's plugin test `test_mrc51_a_nested_child_home_is_kept...` is now `test_mrc53_a_nested_child_home_is_refused...`.
  - The Java and plugin synthetic kept-"home" fixtures were dropped, and the reference doc was rewritten.
  - The kept "directory" (WTA-WT-KEPT) is unchanged.
- **`allow_abbrev=False`.**
  - The clients never send or expand a prefix: the confirm line always spells `--yes --plan`.
  - Prefix resolution only reads an answer. Against the bundled engine a prefix is WTA-USAGE-INVALID, and both clients report it as such, with no confirm and nothing deleted. Tests: plugin `test_mrc53_the_engine_refuses_an_abbreviation...` and Java "MRC-53: the engine refuses an abbreviation ...".
  - Resolution is kept only for a home pinned to a pre-MRC-53 wta.

**Re-run after the reconcile:** `gen-catalog-check.txt` (38 cases), `wta-tests.txt`, `runtests.txt`, `skt-tests.txt`.
