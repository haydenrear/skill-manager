#!/usr/bin/env bash
# R2H-C5 (hidden blocker; plugin skills/skt/src/skt/closeout.py:708 `_output(limit=6000)` keeps the first and last
# 3000 characters, used for the home close-out's refusal at :789-791): the home close-out refuses with two blockers;
# the first carries a long conflicts list, so the second blocker (skill:second-unit) falls in the elided middle.
# Neither the printed plan, nor plan.json, nor the PROBLEM line names it: the hand-back cannot report it, and the
# epic agent clears the first blocker without knowing of the second.
# CONTROL=1: the first blocker's conflicts list is short.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C5${CONTROL:+-control}
n=400; [ -n "$CONTROL" ] && n=3
$PY - $n > $SMSTATE/sm-out <<'PY'
import json, sys
n = int(sys.argv[1])
units = [{"unit": f"skill:u{i}", "status": "unchanged", "files": [f"f{j}" for j in range(30)]} for i in range(20)]
print(json.dumps({"safe": False, "exitCode": 1, "blockers": [
    {"unit": "plugin:first", "status": "diverged", "conflicts": [f"skills/first/path/number-{i}.md" for i in range(n)],
     "remedy": "resolve first"},
    {"unit": "skill:second-unit", "status": "modified", "detail": "uncommitted work only in the worktree home",
     "conflicts": [], "remedy": "commit it"}], "units": units}))
PY
echo 1 > $SMSTATE/sm-exit
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; pc=$?
grep -E 'READY|BLOCKED|PROBLEM' $R/plan.txt | cut -c1-160
inplan=$(grep -c 'second-unit' $R/plan.txt); injson=$(grep -c 'second-unit' $ATT/plan.json)
echo "plan exit $pc; 'second-unit' in printed plan: $inplan, in plan.json: $injson"
if [ "$inplan" -eq 0 ] && [ "$injson" -eq 0 ]; then
  echo "BUG: the home close-out's second blocker skill:second-unit is in neither the printed plan nor plan.json (6000-char cap)"; exit 1; fi
exit 0
