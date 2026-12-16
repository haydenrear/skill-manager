#!/usr/bin/env bash
# R2I-C3 (misreported: the hand-back points at shas that are not there; plugin skills/skt/src/skt/wta.py
# only_here_alarm:840-848, Java WtaAnnouncement.OnlyHere.alarm(); engine caps only_here at 100): a unit repository
# inside the ticket worktree holds 130 commits on a local-only branch. The rehearsal prints
# "130 commit(s) exist only here (wta's listing): <8 shas>, +122 more (--json)", but plan.json / --json name only
# 100 (wta's bound): 30 commits about to be deleted are named by no client output, and the pointer says they are.
# CONTROL=1: 20 such commits (every sha is in --json).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/r2h/lib/co.sh R2I-C3${CONTROL:+-control}
N=130; [ -n "$CONTROL" ] && N=20
U=$WT/.skill-manager/skills/unit; git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main \
  && git checkout -qb side && for i in $(seq 1 $N); do git commit -q --allow-empty -m "c$i"; done && git checkout -q main) >/dev/null 2>&1
co_new '{"push": false}'
SK ticket closeout plan $ID --json > $R/plan.json.out 2>/dev/null; co_plan > $R/plan.txt 2>&1
line=$(grep 'exist only here' $R/plan.txt | head -1); echo "$line" | sed 's#'"$R"'#$R#g' | cut -c1-220
named=$($PY -c '
import json,sys; p=json.load(open(sys.argv[1])); e=p["rehearsal"]["steps"]["worktree-close-out"]
print(sum(len(x.get("commits") or []) for x in e["inside_only_here"]))' $ATT/plan.json)
real=$(git -C $U rev-list --count side --not --remotes)
echo "commits only here (git): $real; shas named in plan.json (--json): $named"
if echo "$line" | grep -q -- '(--json)' && [ "$named" -lt "$real" ]; then
  echo "BUG: the alarm sends the reader to --json for the rest, but --json names $named of $real; $((real-named)) commits are named nowhere"; exit 1; fi
exit 0
