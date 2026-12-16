#!/usr/bin/env bash
# R2I-C2 (strict-reader disagreement -> hidden work in Java; skill-manager WtaAnnouncement.java onlyHere():
# `c.isIntegralNumber()` then `c.asInt()`): the real engine's announcement of a unit repository holding a commit
# only here, patched so only_here_count is 4294967296 (2^32) with an empty only_here list (a count the engine
# could send for a very large history; any integral beyond int). skt reads the count and alarms; Java truncates
# it to 0 and prints "no commit only here (wta's listing)", no !!, insideAlarms()==0. Counts in [2^31, 2^32)
# instead make Java refuse (negative), skt accept: the two readers disagree on the same document.
# CONTROL=1: only_here_count is 5 (an int): both alarm.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/r2h/lib/real.sh R2I-C2${CONTROL:+-control}
unset SKILL_MANAGER_HOME SKT_ROOT_HOME
(mkdir -p $R/p && cd $R/p && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q -b feat $R/wt) >/dev/null 2>&1
U=$R/wt/.skill-manager/skills/unit; mkdir -p $R/wt/.skill-manager/installed; git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main \
  && git checkout -qb local-work && git commit -q --allow-empty -m only-here) >/dev/null 2>&1
(cd $R/p && WTA close-out --worktree $R/wt > $R/doc.json 2>/dev/null)
N=4294967296; [ -n "$CONTROL" ] && N=5
$PY - $R/doc.json $N <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
for e in d["result"]["inside"]:
    for i in e["items"]:
        if i["kind"] == "repository": i.update(only_here_count=int(sys.argv[2]), only_here=[])
json.dump(d, open(sys.argv[1], "w"))
PY
skt=$(PYTHONPATH=$P/skills/skt/src $PY -c '
import json,sys; from skt import wta
a=wta.announcement_of(json.load(open(sys.argv[1]))["result"], required=True)
print("\n".join(l for l in wta.inside_lines(a) if "skills/unit" in l or "only here" in l)); print("SKT_ALARMS=%d" % wta.inside_alarms(a))' $R/doc.json 2>&1)
echo "$skt" | sed 's#'"$R"'#$R#g'
jbang $S/lib/jprobe4/JInside.java $R/doc.json > $R/java.txt 2>$R/java.err
grep -E 'skills/unit|only here|ALARMS|FAILURE' $R/java.txt | sed 's#'"$R"'#$R#g' | sed 's/^/java: /'
if echo "$skt" | grep -q 'SKT_ALARMS=1' && grep -q 'ALARMS=0' $R/java.txt; then
  echo "BUG: skt alarms '$N commit(s) exist only here'; Java reads the same count as 0 and shows no alarm"; exit 1; fi
exit 0
