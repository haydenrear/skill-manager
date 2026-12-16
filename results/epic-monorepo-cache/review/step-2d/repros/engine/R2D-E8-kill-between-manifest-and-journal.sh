#!/bin/bash
# Act.run writes the trash manifest (act.status "acting") BEFORE the store journals. A release killed
# between the two (simulated: os._exit when the store journal is about to be written) leaves an
# "acting" entry that no journal names: `wta journal --resume/--abandon` find nothing, and every
# prune --trash keeps it with WTA-OP-INTERRUPTED "finish or abandon it first" -- forever. The only
# verb that gets past it is --force, which in the same run deletes every OTHER entry holding work.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e8; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H1/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h3 --path $R/H3/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
# an entry that legitimately holds work: h3's published commit, later dropped upstream
git -C H3/wt commit -q --allow-empty -m W3; W=$(git -C H3/wt rev-parse HEAD); git -C H3/wt push -q $R/up HEAD:refs/heads/f3
wta release --checkout $R/H3/wt >/dev/null; git -C up branch -q -D f3
echo "--- release h1, killed after the manifest, before the store journal:"
WTA_KILL_JOURNAL=$ST/wta/journal.json wtaf release --checkout $R/H1/wt; echo "exit=$?"
echo "--- remedies:"; wta journal --store $ST --resume | j; wta journal --store $ST --abandon | j
echo "--- prune --trash --older-than 0:"; wta prune --trash --store $ST --older-than 0 | j
echo "--- the only way past it: --force"; wta prune --trash --store $ST --older-than 0 --force | j
git --git-dir $ST cat-file -e $W 2>/dev/null && [ -n "$(git --git-dir $ST for-each-ref --contains $W)" ] && { echo "W still held"; exit 0; }
echo "LOST: clearing the stranded entry needed --force, which also dropped $W (an entry that held work)"; exit 1
