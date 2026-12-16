#!/bin/bash
# G1/G2 + stale/moved worktree + another home adding a worktree between announce and act.
# The digest covers a worktree's (path, store, id, main) but not its state. Home A's
# registration in store S1 is stale (its directory is gone) and is announced "(missing)".
# Before the act, home B (a different store S2) adds its worktree at that free path.
# The act's digest still matches; the worktree step runs `_remove_dir(path)` and deletes B's
# worktree, which was never announced. Exit 1 = B's worktree deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e1; mkworld $W
git clone -q --bare $W/up $W/remote2.git
P=$W/homes/A/repos/repo
wta add --store $W/stores/s1.git --url $W/remote.git --home-id A --path $P --home $W/homes/A >/dev/null
rm -rf $P                                    # A's worktree goes away: a stale registration
D=$(wta remove --store $W/stores/s1.git --home-id A | jf 'd["result"]["plan"]')
wta remove --store $W/stores/s1.git --home-id A | jf 'd["result"]["text"]' | grep worktree
# home B (another store) adds its worktree at the now-free path and commits work there
wta add --store $W/stores/s2.git --url $W/remote2.git --home-id B --path $P --home $W/homes/B | jf 'd["outcome"]'
echo "B's work" > $P/b.txt
OUT=$(wta remove --store $W/stores/s1.git --home-id A --yes --plan $D)
echo "$OUT" | jf '(d["outcome"], d["result"].get("deleted"))'
if [ ! -e $P/b.txt ]; then echo "BUG: B's worktree $P (store s2, never announced as present) was deleted"; exit 1; fi
echo ok; exit 0
