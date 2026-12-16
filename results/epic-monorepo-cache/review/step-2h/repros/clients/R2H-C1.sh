#!/usr/bin/env bash
# R2H-C1 (hidden work -> loss; plugin skills/skt/src/skt/wta.py _state, `if not alarms: "clean, nothing unpushed"`):
# A unit repository inside the ticket worktree's home holds a local branch `side` whose commit exists nowhere else,
# and a stash. wta lists both in the item's `refs` (refs/heads/side, refs/stash), but skt reduces `refs` to a count
# and judges only HEAD's state, so the rehearsal prints "clean, nothing unpushed; 3 ref(s)" with no `!!`, the plan's
# alarm count is 0, the plan is READY, and apply deletes the side commit and the stash.
# CONTROL=1: the same repository without the side branch and the stash (nothing exists only here).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C1${CONTROL:+-control}
U=$WT/.skill-manager/skills/unit
git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main) >/dev/null 2>&1
if [ -z "$CONTROL" ]; then
  (cd $U && git checkout -qb side && echo y>y && git add y && git commit -qm only-here && git checkout -q main \
     && echo z>>x && git stash -q) >/dev/null 2>&1
fi
SIDE=$(git -C $U rev-parse -q --verify refs/heads/side); STASH=$(git -C $U rev-parse -q --verify refs/stash)
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; pc=$?
grep -E 'READY|BLOCKED|skills/unit' $R/plan.txt | sed 's#'"$R"'#$R#g'
[ $pc -ne 0 ] && { echo "plan blocked: fixed"; exit 0; }
if grep -E '^\s*\|\s+!! repository .*skills/unit' $R/plan.txt >/dev/null; then echo "unit marked !!: fixed"; exit 0; fi
co_apply > $R/apply.txt 2>&1; ac=$?
gone=1; for c in $SIDE $STASH; do git -C $R/uorigin.git cat-file -e $c 2>/dev/null && gone=0; done
echo "apply exit $ac; unit dir exists: $([ -e $U ] && echo yes || echo no)"
if [ -n "$SIDE$STASH" ] && [ $ac -eq 0 ] && [ ! -e $U ] && [ $gone -eq 1 ]; then
  echo "BUG: rehearsal said 'clean, nothing unpushed' (no !!) for $U; apply deleted side@${SIDE:0:12} and stash@${STASH:0:12}, which existed nowhere else"; exit 1; fi
exit 0
