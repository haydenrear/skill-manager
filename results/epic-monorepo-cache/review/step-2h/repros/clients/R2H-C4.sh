#!/usr/bin/env bash
# R2H-C4 (hidden work + doc; engine skill-manager wta/src/wta/plan.py:700 `_git_state` hashes
# `git status --porcelain=v2 --untracked-files=normal`, which shows an untracked DIRECTORY as one line and a modified
# file without its content; clients print it as "N untracked file(s)" -- plugin skt/src/skt/wta.py _state, Java
# WtaAnnouncement.Item.alarms -- and the docs promise "anything that changes inside after the plan is
# WTA-PLAN-CHANGED": plugin skills/skt/references/closeout-agent.md:124-125, worktree-engine.md:233-234):
# The rehearsal lists unit `notes/` as "!! 1 untracked file(s)". After the plan, 40 more files are written into
# notes/ and the modified tracked file gets more work. The digest does not move: apply confirms and deletes all of
# it, with no WTA-PLAN-CHANGED.
# CONTROL=1: nothing is written after the plan (what is deleted is what was listed).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C4${CONTROL:+-control}
U=$WT/.skill-manager/skills/unit; git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main) >/dev/null 2>&1
mkdir -p $U/notes; echo "first note" > $U/notes/1.md; echo "edit 1" >> $U/x
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; pc=$?
grep -E 'READY|BLOCKED|skills/unit|untracked|UNCOMMITTED' $R/plan.txt | sed 's#'"$R"'#$R#g'
[ $pc -ne 0 ] && { echo "plan blocked; cannot reach apply"; exit 0; }
if [ -z "$CONTROL" ]; then
  for i in $(seq 2 41); do echo "a day's work $i" > $U/notes/$i.md; done
  for i in $(seq 2 200); do echo "edit $i" >> $U/x; done
fi
before=$(find $U/notes -type f | wc -l | tr -d ' ')
co_apply > $R/apply.txt 2>&1; ac=$?
echo "apply exit $ac; $(grep -o 'PLAN-CHANGED' $R/apply.txt | head -1)"
if [ $ac -eq 0 ] && [ ! -e $U ] && [ "$before" -gt 1 ]; then
  echo "BUG: the plan listed '1 untracked file(s)'; $before files under notes/ and 199 later edits to x were deleted by apply with no WTA-PLAN-CHANGED"; exit 1; fi
exit 0
