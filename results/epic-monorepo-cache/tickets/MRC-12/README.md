# MRC-12 evidence (#475)

| file | what |
| --- | --- |
| `unit-tests-pre-merge.log` | `jbang RunTests.java` before merging the epic branch. Two failures, both catalogs that list every command and did not yet list `repo publish` / `repo release`; fixed in the same commit. |
| `unit-tests.log` | `jbang RunTests.java` after `git merge origin/epic/monorepo-cache`. The reading the PR reports. |
| `model-currency-counts.txt` | `python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check` |
| `cli-smoke.log` | The mono-repo graph's three new nodes' commands, run by hand against scratch homes and a local bare repository. Not a graph run. |

Commands (agent homes not exported; `SKILL_MANAGER_SHARED_STORE` at a scratch directory):

```
env -u CLAUDE_HOME -u CLAUDE_CONFIG_DIR -u GEMINI_HOME -u SKILL_MANAGER_HOME jbang RunTests.java
python3 scripts/model_currency.py --counts --model-dir specs/desired_program_model --check
```

No graph was run, no TLC, no spec-unit: the ticket's validation is `when: step`.
