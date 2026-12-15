#!/usr/bin/env bash
# R2G-C2 (loss, G2; skill-manager wta/src/wta/plan.py:597-600 _walk + :190 exempt): the walk stops descending at
# every directory with installed/ + skills/, including the worktree's OWN exempt <wt>/.skill-manager. So anything
# under the ticket home -- a worktree of ANOTHER repository with uncommitted work, another skill-manager home -- is
# never seen. `skt ticket closeout apply` (plan made first; these appear after it, inside the gitignored home, so the
# checkout fingerprint is unchanged too) confirms and wta deletes them: no WTA-HOME-NESTED, the other repo's worktree
# is left "prunable". The same two things one directory over (an ignored build/) ARE refused.
# CONTROL=1: put them under $WT/build/ (ignored) instead: WTA-HOME-NESTED, nothing deleted.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C2
printf 'build/\n' >> $REPO/.git/info/exclude
base=$WT/.skill-manager/plugins; [ -n "$CONTROL" ] && base=$WT/build
co_new '{"push": false}'; co_plan >/dev/null || { echo "plan not ready"; exit 2; }
git init -q $R/other && (cd $R/other && echo o>o && git add o && git commit -qm o && git branch side)
git -C $R/other worktree add -q $base/p side; echo "unsaved work" > $base/p/work.txt
mkdir -p $base/child/installed $base/child/skills; echo notes > $base/child/notes
co_apply > $R/apply.txt 2>&1; ac=$?; head -4 $R/apply.txt | cut -c1-200
git -C $R/other worktree list
if [ ! -e $base/p/work.txt ] || [ ! -e $base/child/notes ]; then
  echo "BUG: apply (exit $ac) deleted another repository's worktree (uncommitted work.txt) and another home under $base: never refused"; exit 1; fi
exit 0
