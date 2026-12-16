#!/bin/bash
# DEF-MRC56-001 confirmed (G3/G4): `close-out --worktree` (also remove/release) locks only the
# target's store; a store T found INSIDE the target is listed and re-walked, but not locked
# (plan_close_out_worktree never calls plan.lock for it; run_verb's `unlocked` check compares only
# plan.locks, plan.py:1424). Another process's `wta add --store T` between the re-walk and the
# rename aside (here: a hook in this process after _Act.rewalk returns) succeeds, and home C's
# brand-new worktree loses its store with A/repo -- C was never named.
# CONTROL=1: the same act with no add in the window -> only the announced items go.
# Exit 1 = home C's worktree, added after the re-walk, is left with its store deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e6${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; T=$A/repo/vendor/t.git
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $T --url $W/remote.git --home-id B --path $W/homes/B/repo >/dev/null   # B: a named user of T
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    '
[ "${CONTROL:-}" = 1 ] || export HOOK_CMD="uv run -q --project $C/wta wta add --store $T --home-id C --path $W/homes/C/repo"
wta_hooked close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ -e $W/homes/C/repo/.git ] && [ ! -d $T ]; then
  echo "BUG: home C's worktree (added after the re-walk, never announced) lost its store $T"
  git -C $W/homes/C/repo status 2>&1 | head -1; exit 1; fi
echo ok; exit 0
