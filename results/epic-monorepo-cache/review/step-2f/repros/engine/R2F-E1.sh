#!/bin/bash
# G2 (step-2e amendment: nested homes) + a path reused by another home. close-out --home A lists a
# nested child home B as "kept" -- but B lives INSIDE A's worktree directory (as a project home lives
# inside its project checkout). _walk_home stops descending at every checkout (plan.py:537-540), so B's
# worktree is never seen; A's worktree step then renames A/repo aside and rmtree's it, B's home with it.
# VERB='close-out --worktree <A/repo>' (or 'remove --checkout <A/repo>') shows the same with no keep at all.
# Exit 1 = B's home (announced as kept) deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-f1; mkworld $W
ST=$W/stores/s.git
A=$W/homes/A; B=$A/repo/sub/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $ST --url $W/remote.git --home-id B --path $B/repo --home $B >/dev/null
echo "B's work" > $B/repo/work.txt; git -C $B/repo add work.txt; git -C $B/repo commit -qm "B's work"
VERB=(${VERB:-close-out --home $A})
ANN=$(wta "${VERB[@]}")
echo "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (worktree|branch|record|directory|kept|store)'
D=$(echo "$ANN" | jf 'd["result"]["plan"]')
if [ "${CONTROL:-}" = 1 ]; then echo control: no act; else
wta "${VERB[@]}" --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]], d["result"].get("deleted",{}).get("worktrees") and [w["path"] for w in d["result"]["deleted"]["worktrees"]])'; fi
if [ ! -e $B/repo/work.txt ]; then
  echo "BUG: nested home B ($B), announced as kept, was deleted with A's worktree"; exit 1; fi
echo ok; exit 0
