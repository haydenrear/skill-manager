#!/bin/bash
# prune --trash never judges refs/wta-trash/* inside a store that is itself in the trash.
# release h1 moves home/h1/main (commit C, published at the time) to refs/wta-trash/<op1>/ in S.
# Upstream later deletes the branch: C's only copy is that trash ref (prune of op1 alone keeps it:
# control). Then release h2 empties S, so S itself moves into the trash (op2). Now prune:
# op1's ref item names a store that is gone -> judged [] ; op2's whole-repo judge reads S's roots,
# and store.load skips refs/wta-trash -> judged [] . Both deleted: C is gone. Exit 1 = LOST.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e1; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H1/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C H1/wt commit -q --allow-empty -m "WORK C"; C=$(git -C H1/wt rev-parse HEAD)
git -C H1/wt push -q $R/up HEAD:refs/heads/feature
echo "--- release h1 (C is published on up/feature):"; wta release --checkout $R/H1/wt | j
git -C up branch -q -D feature; git -C up reflog expire --expire=now --all; git -C up gc -q --prune=now
echo "--- control: prune now (S alive) must keep op1:"; wta prune --trash --root $R/stores/trash --older-than 0 | j
echo "--- release h2 (last user: S moves into the trash):"; wta release --checkout $R/H2/wt | j
echo "--- trash list:"; wta trash list --root $R/stores/trash | python3 -c 'import json,sys;d=json.load(sys.stdin);[print(o["op_id"],o["verb"],"holds_work=",o["holds_work"]) for o in d["result"]["ops"]]'
echo "--- prune --trash --older-than 0:"; wta prune --trash --root $R/stores/trash --older-than 0 | j
for g in $(find $R -name objects -type d | sed 's#/objects$##'); do git --git-dir $g cat-file -e $C 2>/dev/null && { echo "C held in $g"; exit 0; }; done
echo "LOST: commit $C (only copy was in the trash) deleted by prune --trash, which reported nothing held"; exit 1
