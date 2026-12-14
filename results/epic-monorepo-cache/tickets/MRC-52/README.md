# MRC-52 evidence

Ticket MRC-52 (skill-manager#559): clients read announcements strictly. Plugin PR haydenrear/tla-spec-dev-plugin#326.

| File | What |
| --- | --- |
| `runtests.txt` | `jbang RunTests.java` in the worktree: ALL PASSED, exit 0 (includes `WtaStrictTest`, 13 passed) |
| `skt-tests.txt` | `SKT_WTA=<worktree>/wta uv run --project skills/skt pytest skills/skt/tests -q` on plugin feature/mrc-52-clients-strict: 915 passed, 3 skipped |
| `red-before-plugin.txt` | `tests/test_wta_strict.py` against plugin 3a7ba110's `src`: 30 failed, 3 passed (controls) |
| `local-signal.txt` | `pytest skills/skt/tests -q -k wta`: 208 passed |
| `repros/` | step-2e R2E-C1..C8 before/after outputs and `summary.txt` |
| `home-close-out.txt` | `skill-manager home close-out` was denied by the permission system; not run |

`WtaStrictTest` does not compile on 32c11d4a (it uses the new `WtaCommand.render`/`refuseOlderEngine`,
`WtaClient.announces` and `printWtaCaseFailure(e, command)`); its behaviour is the repros', each of which exits 1 there.
