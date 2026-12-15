#!/bin/bash
# G2 (moved worktree + reused path): home B moves its worktree into A (mv), and B's old path is
# reused (here: a fresh plain directory). _foreign skips any worktree whose registered path merely
# EXISTS as "a copy of a worktree that is still at its own path" (plan.py:666-668; the planner's
# :766-770 announces it as "a copy ... its store untouched") -- it never checks that what is at the
# registered path is still that worktree. So B's real, moved worktree (its index, its uncommitted
# work) is deleted with A instead of refused as "moved here".
# CONTROL=1: the old path is not reused -> refused WTA-HOME-NESTED ("moved here").
# Exit 1 = B's moved worktree deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e6; mkworld $W
ST=$W/stores/s.git; ST2=$W/stores/t.git; A=$W/homes/A; B=$W/homes/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $ST2 --url $W/remote.git --home-id B --path $B/repo --home $B >/dev/null
echo "B's uncommitted work" > $B/repo/work.txt
mkdir -p $A/sub; mv $B/repo $A/sub/repo
[ "${CONTROL:-}" = 1 ] || { mkdir -p $B/repo; echo "unrelated" > $B/repo/notes.txt; }
VERB=(${VERB:-close-out --home $A})
announce_act "${VERB[@]}"
if [ ! -e $A/sub/repo/work.txt ]; then
  echo "BUG: home B's moved worktree (with uncommitted work) was deleted as 'a copy'"; exit 1; fi
echo ok; exit 0
