# MRC-44 evidence — a released skill-manager ships wta and a tarball smoke runs it

`validation.repository_unit`: the tarball smoke, `.github/scripts/release-tarball-smoke.sh`.

| run | where | result | file |
| --- | --- | --- | --- |
| tarball smoke | macOS (Darwin 27.2.0, java 21, uv 0.13.7), local, merged tree 46ff0cd1 | PASS, 10 checks | `smoke-local-macos.log`, `merged-46ff0cd1.txt` |
| tarball smoke | ubuntu-latest, CI job `release-tarball-smoke`, run 49050988964 | PASS, 9 checks | `smoke-ci-ubuntu.log` |
| smoke on a tarball with no `share/wta` | macOS, local | red: `SMOKE FAIL: tarball has no share/wta/pyproject.toml` | `negative-and-first-run.txt` §1 |
| WtaClient, install without `share/wta` | macOS, local | exit 21, every probe named | `negative-and-first-run.txt` §2 |
| first wta call, cold cache, offline, Python present | macOS, local | ok, venv built offline | `negative-and-first-run.txt` §3 |
| first wta call, offline, no Python >= 3.11 | macOS, local | exit 21 with uv's reason | `negative-and-first-run.txt` §4 |
| `jbang RunTests.java` | macOS, local | ALL PASSED (2180) | `unit-tests.txt` |
| `skill-manager home close-out` | worktree home → project home | custody only (`would-update plugin:tla-spec-dev`) | `home-close-out.txt` |

Local signal for `GOAL-errors-are-cataloged-effects` (`expected_effect`: a released install finds wta):
before, a release tarball had no `share/wta` and WtaClient refused (§2); after, the installed
skill-manager resolves `<prefix>/share/wta` and `wta list` answers `ok`. This enables the goal; it does not
move metrics (a)–(d), which MRC-40 decides.
