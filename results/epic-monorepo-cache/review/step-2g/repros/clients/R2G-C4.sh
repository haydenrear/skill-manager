#!/usr/bin/env bash
# R2G-C4 (silent misreport; plugin skills/skt/src/skt/closeout.py:1215-1216 _confirm_worktree, :1090-1093 apply):
# any confirm answer that is neither ok nor WTA-PLAN-CHANGED is charged "refused" and reported as
# "wta <outcome> (...); nothing was deleted" / "wta refused the worktree close-out: nothing was deleted." -- also for
# outcome error WTA-STEP-FAILED, where wta HAS acted: it deleted the branch (step 0) and renamed the worktree aside
# before the directory removal failed. Its own result.deleted (logged in apply.json) names the deleted branch.
# Trigger: an immutable file (chflags uchg) in an ignored dir of the worktree, so rmtree fails. macOS only.
# CONTROL=1: no immutable file: the apply succeeds and says so.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C4
trap 'chflags -R nouchg $R 2>/dev/null' EXIT
printf 'build/\n' >> $REPO/.git/info/exclude; mkdir -p $WT/build; echo x > $WT/build/f
[ -z "$CONTROL" ] && chflags uchg $WT/build/f
co_new '{"push": false}'; co_plan >/dev/null || { echo "plan not ready"; exit 2; }
co_apply > $R/apply.txt 2>&1; ac=$?; grep -E 'STOPPED|nothing was deleted|WTA-STEP-FAILED|applied' $R/apply.txt | head -4 | cut -c1-160
gone=$(git -C $REPO rev-parse -q --verify refs/heads/ticket/x >/dev/null || echo yes)
echo "apply exit $ac; branch ticket/x deleted: ${gone:-no}"
if [ "$gone" = yes ] && grep -q "nothing was deleted" <(grep -v '^ \{4,\}' $R/apply.txt); then
  echo "BUG: skt says nothing was deleted, but wta deleted refs/heads/ticket/x (and renamed the worktree aside)"; exit 1; fi
exit 0
