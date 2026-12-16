#!/bin/bash
# _self_confirming reads ONE level of the remote's objects/info/alternates. git follows alternates
# recursively. A mirror made with `git clone --bare --shared` from another --shared clone of the
# store borrows the store's objects two hops away; a commit pushed to it advertises fine, so it
# "confirms" the store's unpushed commit, and release deletes the store: the mirror is left
# with a ref to an object only in the trash; prune --trash then judges the trashed store against the
# same mirror (whose ref still advertises) and deletes it: the commit is gone.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e7; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/home1/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C home1/wt commit -q --allow-empty -m "UNPUSHED WORK"; SHA=$(git -C home1/wt rev-parse HEAD)
git clone -q --bare --shared $ST $R/mid.git
git clone -q --bare --shared $R/mid.git $R/mirror.git
echo "mirror alternates: $(cat mirror.git/objects/info/alternates)"
git -C home1/wt push -q $R/mirror.git HEAD:refs/heads/backup
echo "objects in mirror itself: $(find mirror.git/objects -type f -path '*/??/*' | wc -l)"
git --git-dir $ST remote add mirror $R/mirror.git
echo "--- release:"; wta release --checkout $R/home1/wt | j
git --git-dir $R/mirror.git cat-file -e $SHA 2>/dev/null && { echo "held in mirror"; exit 0; }
echo "!! release judged $SHA published via the mirror, which only borrowed it from the store (now in the trash)"
echo "--- prune --trash (judges the trashed store against the same mirror):"; wta prune --trash --root $R/stores/trash --older-than 0 | j
for g in $(find $R -type d -name objects | sed 's#/objects$##'); do git --git-dir $g cat-file -e $SHA 2>/dev/null && { echo "held in $g"; exit 2; }; done
echo "LOST: $SHA is in no repository; the mirror's ref dangles"; git --git-dir $R/mirror.git fsck 2>&1 | head -2; exit 1
