#!/usr/bin/env bash
# R2H-C6 (misreport, strict-reader edge; plugin skills/skt/src/skt/wta.py:843 `has_state = "status" in item`, :845/:850
# `item.get(key) or []/{}`; skill-manager WtaAnnouncement.java:294 `i.has("status")`): the real engine's announcement
# of a unit repository with 1 uncommitted change, patched so the item has NO `status` key (an engine that omits it,
# older or newer). Both strict readers accept it and both drop every alarm: skt prints no `!!` and the uncommitted
# change disappears from the listing, Java's insideAlarms() is 0. (skt also reads refs: [] / 0 and users: {} as
# "none", where Java refuses refs: [] -- the two readers disagree on the same document.)
# CONTROL=1: the unpatched document (status present): both mark it !!.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/real.sh R2H-C6${CONTROL:+-control}
unset SKILL_MANAGER_HOME SKT_ROOT_HOME
(mkdir -p $R/p && cd $R/p && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q -b feat $R/wt) >/dev/null 2>&1
U=$R/wt/.skill-manager/skills/unit; mkdir -p $R/wt/.skill-manager/installed; git init -q --bare $R/uorigin.git
(git clone -q $R/uorigin.git $U && cd $U && echo x>x && git add x && git commit -qm x && git push -q -u origin main && echo w>>x) >/dev/null 2>&1
(cd $R/p && WTA close-out --worktree $R/wt > $R/doc.json 2>/dev/null)
$PY - $R/doc.json "${CONTROL:-}" <<'PY'
import json, sys
p, control = sys.argv[1], sys.argv[2]
d = json.load(open(p))
for e in d["result"]["inside"]:
    for i in e["items"]:
        if i["kind"] == "repository" and not control:
            i.pop("status")
json.dump(d, open(p, "w"))
PY
skt_line=$(PYTHONPATH=$P/skills/skt/src $PY -c '
import json,sys; from skt import wta
r=json.load(open(sys.argv[1]))["result"]; a=wta.announcement_of(r, required=True)
print("\n".join(l for l in wta.inside_lines(a) if "skills/unit" in l or "!!" in l)); print("SKT_ALARMS=%d" % wta.inside_alarms(a))' $R/doc.json 2>&1)
echo "$skt_line" | sed 's#'"$R"'#$R#g'
jbang $S/lib/jprobe4/JInside.java $R/doc.json > $R/java.txt 2>$R/java.err
grep -E 'skills/unit|ALARMS|FAILURE|!!' $R/java.txt | sed 's#'"$R"'#$R#g'
if echo "$skt_line" | grep -q 'SKT_ALARMS=0' && grep -q 'ALARMS=0' $R/java.txt; then
  echo "BUG: a repository whose changes=1 is read by both strict readers, with no alarm and no SKM-WTA-DISAGREES, because its status key is absent"; exit 1; fi
exit 0
