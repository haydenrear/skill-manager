#!/usr/bin/env bash
# DEF-MRC52-002 re-check: the old spelling remains in git-issue-workflow/SKILL.md:148 and in the two eval
# cases; the alias keeps it working (stderr deprecation line, same exit). The eval briefs are now stale against
# the code: evals/skt/regen_closeout_briefs.py --check exits 1 (build_brief says `skt ticket closeout plan`).
# Read-only against the plugin checkout (no -I so PYTHONDONTWRITEBYTECODE is honoured).
P=/private/tmp/claude-501/s/781985507452/scratchpad/step2/plugin
grep -rn 'skt closeout' $P/skills/git-issue-workflow/SKILL.md $P/evals/skt/*/case.yaml | sed "s#$P/##"
PYTHONDONTWRITEBYTECODE=1 /opt/homebrew/bin/python3 $P/evals/skt/regen_closeout_briefs.py --check; rc=$?
[ $rc -ne 0 ] && { echo "BUG: (DEF-MRC52-002 still open) old spelling in SKILL.md/evals; eval briefs stale (regen --check exit $rc)"; exit 1; }
exit 0
