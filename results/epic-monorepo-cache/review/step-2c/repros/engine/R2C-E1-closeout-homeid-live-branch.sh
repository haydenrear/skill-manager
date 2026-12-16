#!/bin/bash
# close-out --home-id X moves X's namespace branch to the trash although a LIVE worktree
# outside the home has it checked out. The worktree is left on an unborn branch.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e1; rm -rf $R; mkdir -p $R/H; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id X --path $R/elsewhere/wt --home $R/H >/dev/null
wta add --store-root $R/stores --url $R/up --home-id Y --path $R/H/wt --home $R/H >/dev/null   # the home H holds Y's checkout
git -C elsewhere/wt commit -q --allow-empty -m "LOCAL WORK"
SHA=$(git -C elsewhere/wt rev-parse HEAD)
git -C elsewhere/wt push -q $R/up HEAD:refs/heads/x-pushed   # published, so custody passes
echo "uncommitted staged edit" > elsewhere/wt/f; git -C elsewhere/wt add f
echo "--- close-out of H (holds Y) naming --home-id X:"
wta close-out --home $R/H --home-id X | j
echo "--- the live worktree now:"
git -C elsewhere/wt rev-parse --verify -q HEAD || { echo "LOST: live worktree $R/elsewhere/wt has no HEAD commit (its branch was deleted); work $SHA only in refs/wta-trash"; git -C elsewhere/wt status | head -3; exit 1; }
