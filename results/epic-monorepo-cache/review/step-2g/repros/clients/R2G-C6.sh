#!/usr/bin/env bash
# R2G-C6 (doc; plugin d0d42e91): after MRC-55 an EPIC TICKET agent must not run `home close-out` and never passes
# --yes; it rehearses `skt ticket closeout plan` and hands the plan back. Three references still tell it otherwise:
#   skills/git-issue/references/epic-assignment.md:143   "Before stopping, run skill-manager home close-out ..." (DEF-MRC55-001)
#   skills/git-issue-workflow/references/complete.md:339 checklist "epic ticket: gate run read-only, verdict in the PR body"
#   skills/git-issue/references/regression-close.md:284  "Epic tickets instead: `home close-out` run as a read-only gate"
# and skills/skt/references/worktree-engine.md:123-125 tells "the agent" to read the set and "run the last line"
# (the --yes --plan confirm), with no word that a ticket agent's worktree close-out is the epic agent's to apply.
# CONTROL=1: the same check on a copy whose four spots say "rehearse skt ticket closeout plan; never apply".
P=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/plugin/skills
if [ -n "$CONTROL" ]; then
  C=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/run/R2G-C6; rm -rf $C; mkdir -p $C; cp -R $P/git-issue $P/git-issue-workflow $P/skt $C/; P=$C
  sed -i '' '143s/.*/  rehearse `skt ticket closeout plan` (never apply)/' $P/git-issue/references/epic-assignment.md
  sed -i '' '339s/epic ticket: gate run read-only/epic ticket: rehearse skt ticket closeout plan instead/' $P/git-issue-workflow/references/complete.md
  sed -i '' '284s/`home close-out` run as a read-only gate/rehearse skt ticket closeout plan/' $P/git-issue/references/regression-close.md
  sed -i '' '124s/and runs the$/and hands the/' $P/skt/references/worktree-engine.md
fi
bad=0
grep -n 'home close-out --home' $P/git-issue/references/epic-assignment.md && bad=1
grep -n 'epic ticket: gate run read-only' $P/git-issue-workflow/references/complete.md && bad=1
grep -n 'Epic tickets instead: `home close-out` run' $P/git-issue/references/regression-close.md && bad=1
grep -n 'and runs the$' $P/skt/references/worktree-engine.md && bad=1
[ $bad = 1 ] && { echo "BUG: references still tell a ticket agent to run home close-out / run the --yes confirm"; exit 1; }
exit 0
