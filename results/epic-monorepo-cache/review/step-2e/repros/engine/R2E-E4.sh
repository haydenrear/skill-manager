#!/bin/bash
# G3 + "a user adding worktrees between the steps of an act". `release` of the last home runs the
# worktree step, then the store step. The store step's re-check (_store_changed -> _others_hold,
# plan.py:166) ignores every registration whose id is in the plan's `planned` ids. git names a
# worktree's admin dir after the path's basename, so a worktree a user adds between the two steps
# at any `.../repo` path reuses the freed id `repo`: the re-check counts it as the one being
# deleted, and the store goes while another worktree is registered in it. Exit 1 = store deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e4; mkworld $W
ST=$W/stores/s.git
wta add --store $ST --url $W/remote.git --home-id A --path $W/homes/A/repo --home $W/homes/A >/dev/null
ARGV=(release --store $ST --home-id A)
D=$(wta "${ARGV[@]}" | jf 'd["result"]["plan"]')
OUT=$(uv run -q --project $C/wta python $S/repros/R2E-E4.py $ST $W/user/repo "${ARGV[@]}" --yes --plan $D); echo "$OUT"
if [ ! -d $ST ] && [ -e $W/user/repo/.git ]; then
  echo "BUG: store deleted while $W/user/repo was registered in it (now: $(git -C $W/user/repo status 2>&1 | head -1))"; exit 1; fi
echo ok; exit 0
