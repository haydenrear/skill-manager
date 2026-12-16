#!/usr/bin/env bash
# R2I-C4 (doc / role; DEF-MRC59-002; plugin skills/skt/src/skt/closeout.py epic_ticket():553-557, print_plan:1071-1085):
# an ORDINARY ticket (scope ticket, no assignment block) in a repository that keeps any epic/* branch -- both real
# repos keep five (`git ls-remote --heads origin 'epic/*'` in skill-manager and tla-spec-dev-plugin) -- is planned
# under the epic rule: "only the epic agent applies it ... This agent does not", no apply line, while
# git-issue-workflow/SKILL.md tells that same ordinary ticket "You are the ticket's owner, so you apply each".
# There is no epic agent: the R2H-C8 contradiction is unchanged wherever an epic branch exists.
# CONTROL=1: the same ordinary ticket in a repository with no epic/* branch: the ordinary role line.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/r2h/lib/co.sh R2I-C4${CONTROL:+-control}
# a finished epic's branch, left on the remote (as in both real repos)
[ -z "$CONTROL" ] && (cd $REPO && git push -q origin main:refs/heads/epic/old-finished && git fetch -q origin) >/dev/null 2>&1
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; echo "plan exit $?"
grep -E 'READY|only the epic agent|not an epic ticket|^apply' $R/plan.txt | sed 's#'"$R"'#$R#g' | cut -c1-200
echo "SKILL.md: ordinary ticket 'you apply each' lines: $(grep -c "ticket's owner, so you apply each" $P/skills/git-issue-workflow/SKILL.md)"
if grep -q 'only the epic agent applies it' $R/plan.txt && grep -q "ticket's owner, so you apply each" $P/skills/git-issue-workflow/SKILL.md; then
  echo "BUG: an ordinary ticket is told only an (absent) epic agent applies its close-out, because a stale epic/* branch exists"; exit 1; fi
exit 0
