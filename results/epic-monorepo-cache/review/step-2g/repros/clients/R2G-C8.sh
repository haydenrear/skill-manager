#!/usr/bin/env bash
# R2G-C8 (silent misreport, low; plugin skills/skt/src/skt/closeout.py:430-437 closes_worktree, :351 validate_draft):
# only the JSON literal `false` turns the close-out off (`is False`); "false", 0, "no" are not rejected by
# validate_draft and plan the worktree's deletion. With a commit_message too, the blocker then tells the agent to
# "Apply the plan with close_worktree false" -- which it believes it did.
# CONTROL=1: close_worktree false (the literal): no close-out steps.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C8
v='"false"'; [ -n "$CONTROL" ] && v=false
co_new "{\"push\": false, \"close_worktree\": $v}"; co_plan > $R/plan.txt; pc=$?
grep -E 'READY|BLOCKED|worktree-close-out' $R/plan.txt | head -2 | cut -c1-160
if grep -q 'worktree-close-out' $R/plan.txt; then
  echo "BUG: draft close_worktree $v (plan exit $pc) still plans wta close-out --worktree; validate_draft accepted it"; exit 1; fi
exit 0
