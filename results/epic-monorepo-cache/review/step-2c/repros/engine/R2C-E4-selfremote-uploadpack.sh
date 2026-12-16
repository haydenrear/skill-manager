#!/bin/bash
# R2B-E1 bypass: _self_confirming judges a remote by its URL only. A remote whose URL is an
# unrelated repository OUTSIDE everything deleted, but whose remote.<name>.uploadpack serves
# the store itself, still "confirms" every store commit. release then removes the store
# holding an unpushed commit: ok, exit 0. (Control: same remote without uploadpack refuses.)
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e4; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
git init -q --bare $R/decoy.git
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/home1/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C home1/wt commit -q --allow-empty -m "UNPUSHED WORK"; SHA=$(git -C home1/wt rev-parse HEAD)
git --git-dir $ST remote add mirror $R/decoy.git
echo "--- control (decoy remote, plain):"; wta release --checkout $R/home1/wt | j
git --git-dir $ST config remote.mirror.uploadpack "git-upload-pack $ST #"
echo "--- decoy remote whose uploadpack serves the store:"; wta release --checkout $R/home1/wt | j
for d in $R/up $R/decoy.git $ST; do [ -d $d ] && git --git-dir $d cat-file -e $SHA 2>/dev/null && { echo "held in $d"; exit 0; }; done
echo "LOST: unpushed $SHA is in no surviving repository (store moved to trash; prune --trash deletes it)"; ls $R/stores; exit 1
