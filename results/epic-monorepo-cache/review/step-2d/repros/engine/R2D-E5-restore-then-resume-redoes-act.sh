#!/bin/bash
# `wta trash restore` of a failed act's entry puts everything back and deletes the entry, but leaves
# the act's journal in the store. The next mutating verb on the store -- here `wta remove` of ANOTHER
# home -- "finishes the interrupted release": _act_trash re-creates the entry from the journal, every
# step is "not done" (restored), so the whole release runs again, unjudged: the restored checkout,
# with the work the user did after restoring it, goes back into the trash. Exit 1 = redone.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e5; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H1/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h3 --path $R/H3/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
echo "--- release h1, registration move fails (injected):"
OP=$(WTA_FAIL_SRC=$ST/worktrees/wt wtaf release --checkout $R/H1/wt | python3 -c 'import json,sys,re;d=json.load(sys.stdin);print(re.search(r"trash \((.*?)\)",d["cases"][0]["detail"]).group(1).rsplit("/",1)[1])')
echo "op=$OP"
echo "--- the user restores it instead (changed their mind):"; wta trash restore $OP --store $ST | j
git -C H1/wt status --short --branch | head -2
echo "new work after the restore" > H1/wt/IDEAS.md
echo "journal still in the store: $([ -f $ST/wta/journal.json ] && echo yes || echo no)"
echo "--- remove h2's worktree (another home):"; wta remove --checkout $R/H2/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[(c["id"],c["detail"][:110]) for c in d["cases"]])'
[ -f H1/wt/IDEAS.md ] && { echo "restored checkout kept"; exit 0; }
echo "LOST(to trash): the restored h1 checkout and IDEAS.md were released again, unjudged, by \`wta remove\` of h2"
find $R/stores/trash -name IDEAS.md; exit 1
