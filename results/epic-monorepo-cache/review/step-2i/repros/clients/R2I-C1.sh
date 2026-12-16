#!/usr/bin/env bash
# R2I-C1 (misreported state; plugin skills/skt/src/skt/wta.py _state:1085-1091): with MRC-58's count present,
# skt drops the "no upstream" alarm (correct: the count answers it) but then prints
# "HEAD: no uncommitted change, its branch is on its upstream" for a branch that HAS NO upstream -- with a
# "!! N commit(s) exist only here" alarm for that very branch on the next line. Java (headAlarms) does not say it,
# so the two clients disagree on the same document.
# CONTROL=1: the branch tracks origin/main and holds no commit only here (the claim is true).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/r2h/lib/real.sh R2I-C1${CONTROL:+-control}
unset SKILL_MANAGER_HOME SKT_ROOT_HOME
(mkdir -p $R/p && cd $R/p && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q -b feat $R/wt) >/dev/null 2>&1
U=$R/wt/.skill-manager/skills/unit; mkdir -p $R/wt/.skill-manager/installed; git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main) >/dev/null 2>&1
[ -z "$CONTROL" ] && (cd $U && git checkout -qb local-work && git commit -q --allow-empty -m only-here) >/dev/null 2>&1
(cd $R/p && WTA close-out --worktree $R/wt > $R/doc.json 2>/dev/null)
skt=$(PYTHONPATH=$P/skills/skt/src $PY -c '
import json,sys; from skt import wta
a=wta.announcement_of(json.load(open(sys.argv[1]))["result"], required=True)
print("\n".join(l for l in wta.inside_lines(a) if "skills/unit" in l or "only here" in l))' $R/doc.json 2>&1)
echo "$skt" | sed 's#'"$R"'#$R#g'
up=$(git -C $U rev-parse --abbrev-ref '@{u}' 2>/dev/null || echo NONE); echo "git: HEAD's upstream = $up"
jbang $S/lib/jprobe4/JInside.java $R/doc.json 2>/dev/null | grep -E 'skills/unit' | sed 's#'"$R"'#$R#g' | sed 's/^/java: /'
if [ "$up" = NONE ] && echo "$skt" | grep -q 'its branch is on its upstream'; then
  echo "BUG: skt says 'its branch is on its upstream' for a branch with no upstream (Java does not)"; exit 1; fi
exit 0
