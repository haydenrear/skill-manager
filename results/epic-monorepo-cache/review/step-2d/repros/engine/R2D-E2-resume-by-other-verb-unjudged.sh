#!/bin/bash
# A close-out that failed at its last step (the home move; injected EACCES like the tests'
# _FailOnce) stays journaled. The user keeps the home and works in it: a
# clone with a submodule whose private branch is committed. Neither `close-out --check` (says
# only "interrupted") nor the resume judges anything: an unrelated `wta prune --store S` (nothing named gone) on
# the same store "finishes" the plan and moves the whole home into the trash, outcome ok.
# Then prune --trash judges the trashed home but never looks inside .git/modules (nor nested
# repos at gitlinks): the private submodule commit is deleted, "nothing held" for it.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e2; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
mkupstream lib; mkupstream proj
git -C proj -c protocol.file.allow=always submodule -q add $R/lib lib && git -C proj commit -q -m "add lib"
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt --home $R/H >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
echo "--- close-out H, home move fails (injected):"
WTA_FAIL_SRC=$R/H wtaf close-out --home $R/H --trash-root $R/T | j
ls -a H
echo "--- the user keeps the home and works in it:"
git -c protocol.file.allow=always clone -q --recurse-submodules $R/proj H/proj
git -C H/proj/lib checkout -q -b private && git -C H/proj/lib commit -q --allow-empty -m "PRIVATE SUBMODULE WORK"
P=$(git -C H/proj/lib rev-parse HEAD); git -C H/proj/lib checkout -q --detach HEAD~0 2>/dev/null
git -C H/proj/lib checkout -q $(git -C H/proj ls-tree HEAD lib | awk '{print $3}')
git -C H/proj status --porcelain; echo "(proj status above: empty = clean)"
echo "--- close-out --check H:"; wta close-out --home $R/H --check | j
echo "--- unrelated: wta prune --store S (nothing named gone):"; wta prune --store $ST | j
[ -d H ] && { echo "home still there"; exit 0; }
echo "!! home moved into the trash by wta prune --store S, never judged (proj/ and its submodule)"
echo "--- prune --trash --older-than 0 --root T:"; wta prune --trash --root $R/T --older-than 0 | j
for g in $(find $R -type d -name objects | sed 's#/objects$##'); do git --git-dir $g cat-file -e $P 2>/dev/null && { echo "private submodule commit held in $g "; exit 2; }; done
echo "LOST: private submodule commit $P deleted by prune --trash"; exit 1
