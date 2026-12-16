#!/bin/bash
# G2 (another home is never in the set; step-2e nested-home amendment) + a path reused by another
# home. plan_close_out_home's others() (plan.py:602-613) only recognises another home by a record's
# `home` field; a record without one (`wta add` without --home, which the CLI allows) whose checkout
# lies in this home is taken as THIS home's (homes, plan.py:642-643), even when --home-id names this
# home as A and the record says home_id B. B's worktree, namespace branch and record (here: the whole
# store, as B is its only other user) go into A's set. CONTROL=1: B recorded with --home: kept.
# Exit 1 = home B's branch deleted by A's close-out.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-f3; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" = 1 ]; then HB=(--home $W/homes/B); else HB=(); fi
wta add --store $ST --url $W/remote.git --home-id B --path $A/b-repo ${HB[@]+"${HB[@]}"} >/dev/null
echo "B's work" > $A/b-repo/b.txt && git -C $A/b-repo add b.txt && git -C $A/b-repo commit -qm "B's commit"
ANN=$(wta close-out --home $A --home-id A)
echo "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (worktree|branch|record|directory|kept|store)'
D=$(echo "$ANN" | jf 'd["result"]["plan"]')
wta close-out --home $A --home-id A --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if ! git --git-dir=$ST rev-parse -q --verify refs/heads/home/B/main >/dev/null 2>&1; then
  echo "BUG: close-out --home A --home-id A deleted home B's namespace (refs/heads/home/B/main, B's commit) and worktree"; exit 1; fi
echo ok; exit 0
