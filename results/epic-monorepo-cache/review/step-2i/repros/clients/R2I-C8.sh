#!/usr/bin/env bash
# R2I-C8 (wording: a "clean"/"(none)" line beside work; plugin skills/skt/src/skt/wta.py information_lines():1197-1209
# via announcement_lines, Java WtaCaseRendering.announcement():155-162): the target worktree holds a commit only
# here (refs/worktree/keep; wta names it, !!), and nothing else. The rehearsal's information block for that same
# worktree then prints "git status --short: (clean)" and "git log --oneline @{u}..: (none)", with no word that the
# row above carries !! (skt status says "their own git status lines are empty, but N item(s) ... carry !!"; the
# close-out plan and the Java receipt do not).
# CONTROL=1: no commit only here (the "(clean)" line is the whole truth).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/r2h/lib/co.sh R2I-C8${CONTROL:+-control}
[ -z "$CONTROL" ] && (cd $WT && c=$(git commit-tree -p HEAD -m wt-only HEAD^{tree}) && git update-ref refs/worktree/keep $c)
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; echo "plan exit $?"
grep -E 'exist only here|\(clean\)|@\{u\}\.\.|carry !!' $R/plan.txt | sed 's#'"$R"'#$R#g' | cut -c1-160
if grep -q 'exist only here' $R/plan.txt && grep -q '(clean)' $R/plan.txt && ! grep -q 'carry !!' $R/plan.txt; then
  echo "BUG: the same worktree is '!! 1 commit(s) exist only here' and, unqualified, 'git status --short: (clean)' / '@{u}..: (none)'"; exit 1; fi
exit 0
