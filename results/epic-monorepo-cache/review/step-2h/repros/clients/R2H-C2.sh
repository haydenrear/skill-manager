#!/usr/bin/env bash
# R2H-C2 (hidden work; skill-manager src/main/java/dev/skillmanager/wta/WtaAnnouncement.java Item.alarms()/state():
# alarms read only HEAD's state, state() then says "clean, nothing unpushed"): the Java client renders the real
# engine's announcement of a worktree whose home holds a unit repository with a branch `side` that exists nowhere
# else and a stash as "clean, nothing unpushed; 3 ref(s)", no `!!`, insideAlarms()==0. Same mechanism as R2H-C1.
# CONTROL=1: no side branch and no stash.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/real.sh R2H-C2${CONTROL:+-control}
unset SKILL_MANAGER_HOME SKT_ROOT_HOME
(mkdir -p $R/p && cd $R/p && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q -b feat $R/wt) >/dev/null 2>&1
U=$R/wt/.skill-manager/skills/unit; mkdir -p $R/wt/.skill-manager/installed
git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main) >/dev/null 2>&1
[ -z "$CONTROL" ] && (cd $U && git checkout -qb side && echo y>y && git add y && git commit -qm only-here && git checkout -q main && echo z>>x && git stash -q) >/dev/null 2>&1
(cd $R/p && WTA close-out --worktree $R/wt > $R/doc.json 2>/dev/null)
jbang $S/lib/jprobe4/JInside.java $R/doc.json > $R/java.txt 2>$R/java.err
grep -E 'skills/unit|ALARMS|FAILURE' $R/java.txt | sed 's#'"$R"'#$R#g'
uniq=$(git -C $U for-each-ref --format='%(objectname)' refs/heads/side refs/stash | while read c; do git -C $R/uorigin.git cat-file -e $c 2>/dev/null || echo $c; done)
line=$(grep -E 'repository .*skills/unit' $R/java.txt)
if [ -n "$uniq" ] && grep -q 'ALARMS=0' $R/java.txt && ! printf '%s' "$line" | grep -q '!!'; then
  echo "BUG: Java renders the unit as '$(printf '%s' "$line" | grep -o 'clean, nothing unpushed')' with no !! and insideAlarms()=0, while $(echo $uniq | wc -w | tr -d ' ') of its refs exist nowhere else"; exit 1; fi
exit 0
