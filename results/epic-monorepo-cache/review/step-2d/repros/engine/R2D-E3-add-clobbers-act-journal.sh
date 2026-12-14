#!/bin/bash
# `wta add` never finishes an interrupted act: its journal() context OVERWRITES <store>/wta/journal.json
# with its own entry and deletes it on success. A release that failed part way (injected EACCES on its
# registration move, as the tests do) loses its only store journal. Afterwards the printed remedies
# (`wta journal --store S --resume|--abandon`) find nothing, `wta list` shows no interrupted op, and
# prune --trash keeps the half-done entry forever ("finish or abandon it first") -- only --force,
# which also deletes every entry that holds work, gets past it. Exit 1 = journal lost.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e3; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H1/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
echo "--- release h1, registration move fails (injected):"
WTA_FAIL_SRC=$ST/worktrees/wt wtaf release --checkout $R/H1/wt | j
echo "store journal: $(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["act"]["op_id"])' $ST/wta/journal.json 2>&1)"
echo "--- wta add h3 on the same store:"; wta add --store $ST --home-id h3 --path $R/H3/wt | j
echo "--- the remedies:"; wta journal --store $ST --resume | j; wta journal --store $ST --abandon | j
wta list --store $ST | python3 -c 'import json,sys;d=json.load(sys.stdin)["result"];print("list interrupted:",d.get("interrupted") or d.get("journal"))'
echo "--- prune --trash --older-than 0:"; wta prune --trash --store $ST --older-than 0 | j
[ -f $ST/wta/journal.json ] && { echo "journal kept"; exit 0; }
echo "LOST: the failed release's journal was overwritten and deleted by wta add; its act can be neither resumed nor abandoned"; exit 1
