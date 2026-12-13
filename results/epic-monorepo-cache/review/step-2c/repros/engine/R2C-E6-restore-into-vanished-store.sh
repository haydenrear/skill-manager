#!/bin/bash
# `wta trash restore` restores a registration dir into a store that a LATER operation removed:
# dst does not exist, so it is not blocked; mkdir(parents) fabricates <store>/worktrees/<id>
# and <store>/wta/homes at the old store path. Restore reports ok, the restored checkout is not
# a git checkout, and the later op's trash (the real store) can no longer be restored: its
# path "exists again".
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e6; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H1/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
OP1=$(wta remove --checkout $R/H1/wt | python3 -c 'import json,sys;print(json.load(sys.stdin)["result"]["trash"]["op_id"])')
wta release --checkout $R/H1/wt >/dev/null 2>&1; wta release --store $ST --home-id h1 | j   # forget h1
OP2=$(wta release --checkout $R/H2/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["result"]["trash"]["op_id"]) if d["outcome"]=="ok" else print("x",d)')
echo "op1=$OP1 op2=$OP2 store present? $(ls -d $ST 2>/dev/null || echo no)"
echo "--- restore op1 (the remove, older):"; wta trash restore $OP1 --root $R/stores/trash | j
echo "store dir now:"; find $ST -maxdepth 2 2>/dev/null | head
echo "--- restore op2 (the release that removed the real store):"; wta trash restore $OP2 --root $R/stores/trash | j
git -C $R/H1/wt rev-parse HEAD >/dev/null 2>&1 || { echo "LOST: restore said ok but $R/H1/wt is not a git checkout, and $ST is a fabricated non-repository"; exit 1; }
