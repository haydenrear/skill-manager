#!/usr/bin/env bash
# R2H-C3 (hidden work; plugin skills/skt/src/skt/wta.py _deletion_block: `deletes[:MAX_TEXT_RISKY]` (6), and
# deletion_rows puts the inside items last): a ticket worktree whose home holds five unit checkouts, the last with
# an uncommitted change. `skt status` text shows the first 6 deletion rows and "… +3 more"; the `!! 1 UNCOMMITTED`
# row is among the hidden ones, no line of the text carries `!!`, and the next block says "git reports nothing
# uncommitted and nothing unpushed in any of them". Only --json has it.
# CONTROL=1: the uncommitted change is in unit-a, the first inside row (shown).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C3${CONTROL:+-control}
git init -q --bare $R/uorigin.git
(cd $R && git clone -q uorigin.git seed && cd seed && echo x>x && git add x && git commit -qm x && git push -q origin HEAD:main) >/dev/null 2>&1
for n in a b c d e; do git clone -q $R/uorigin.git $WT/.skill-manager/skills/unit-$n 2>/dev/null; done
dirty=e; [ -n "$CONTROL" ] && dirty=a
echo "work that exists only here" >> $WT/.skill-manager/skills/unit-$dirty/x
cd $REPO
SKILL_MANAGER_HOME=$REPO/.skill-manager SKT status > $R/status.txt 2>&1
SKILL_MANAGER_HOME=$REPO/.skill-manager SKT status --json > $R/status.json 2>/dev/null
sed -n '/^worktrees/,/^plugins/p' $R/status.txt | sed 's#'"$R"'#$R#g; s#  \[wta close-out.*##'
json_alarm=$(grep -c 'UNCOMMITTED' $R/status.json)
if [ "$json_alarm" -gt 0 ] && ! grep -q '!!' $R/status.txt; then
  echo "BUG: --json carries '!! 1 UNCOMMITTED change(s)' for unit-e; the text status shows no !! at all (row cut by '… +N more')"; exit 1; fi
exit 0
