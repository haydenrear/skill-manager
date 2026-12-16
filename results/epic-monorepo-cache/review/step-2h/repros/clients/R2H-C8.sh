#!/usr/bin/env bash
# R2H-C8 (doc / role contradiction for an ORDINARY ticket; plugin skills/skt/src/skt/closeout.py CLOSEOUT_ROLE,
# printed for every ticket plan that closes a linked worktree (closes_worktree has no epic condition), and
# skills/git-issue-workflow/SKILL.md:150-155 "Moves 1-5 ... `skt ticket closeout apply <id> --accept <digest>` runs
# them in this order"): an unmarked ticket (no epic) drafts the ordinary close (commit + worktree), as SKILL.md says.
# The plan is BLOCKED ("Local steps run in an earlier plan") and says "Only the epic agent applies, at retire" --
# there is no epic agent. The ordinary sequence the skill documents cannot be applied by anyone, and the role line
# tells the only agent there is not to apply.
# CONTROL=1: the documented sequence is not exercised (close_worktree false, the ordinary moves without removal).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C8${CONTROL:+-control}
echo change >> $WT/a
extra=; [ -n "$CONTROL" ] && extra=', "close_worktree": false'
co_new "{\"push\": false, \"commit_message\": \"feat: x\"$extra}"
co_plan > $R/plan.txt 2>&1; pc=$?
grep -E 'READY|BLOCKED|Only the epic agent|PROBLEM' $R/plan.txt | cut -c1-200
doc=$(grep -c 'closeout apply <id> --accept <digest>` runs' $P/skills/git-issue-workflow/SKILL.md)
echo "plan exit $pc; SKILL.md ordinary-close line present: $doc"
if [ $pc -ne 0 ] && grep -q 'Only the epic agent applies' $R/plan.txt && [ "$doc" -gt 0 ]; then
  echo "BUG: SKILL.md tells an ordinary ticket to apply moves 1-5 in one plan; skt blocks that plan and says only an (absent) epic agent applies"; exit 1; fi
exit 0
