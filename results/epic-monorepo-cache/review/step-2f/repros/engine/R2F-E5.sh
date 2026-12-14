#!/bin/bash
# G2 (step-2e amendment: a nested home is another home, kept, never deleted) + another home's
# worktree in this home. plan_close_out_home computes `nested` only from the records of stores
# OUTSIDE the home (plan.py:598-601). A child home B nested in home A whose worktree is of a store
# INSIDE A (A's own store -- e.g. a home's unit cache) is not seen as a home at all: the inside store's
# registrations all lie inside A, so the plan announces A's directory and the store, and the act
# deletes B's home, B's worktree and B's namespace. CONTROL=1 puts the store outside A: B is kept.
# Exit 1 = nested home B deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-f5; mkworld $W
A=$W/homes/A; B=$A/sub/B
if [ "${CONTROL:-}" = 1 ]; then ST=$W/stores/s.git; else ST=$A/stores/s.git; fi
mkdir -p $A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $ST --url $W/remote.git --home-id B --path $B/repo --home $B >/dev/null
echo "B's uncommitted work" > $B/repo/work.txt
ANN=$(wta close-out --home $A)
echo "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (worktree|branch|record|directory|kept|store)'
D=$(echo "$ANN" | jf 'd["result"]["plan"]')
wta close-out --home $A --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $B/repo/work.txt ]; then
  echo "BUG: nested home B ($B) -- another home -- was deleted by close-out --home A, never announced as a home"; exit 1; fi
echo ok; exit 0
