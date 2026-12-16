#!/bin/bash
# G2 (nested homes) + a permission error. _walk_home (plan.py:535) walks with onerror=lambda e: None,
# so a subdirectory it cannot list hides whatever is inside it: a nested home B there (its worktree of
# another store S2) is neither found nor kept, the plan announces home A's directory whole, and the
# act's _rmtree (plan.py:756-766) chmods its way in (onerror makes the dir writable/searchable and
# retries); on Python 3.13 the retried os.open raises TypeError, the act dies after the rename, and
# B's worktree sits inside .A.wta-deleting-*, which the re-run (leftover sweep) deletes whole. Exit 1 = B's worktree deleted. CONTROL=1: the dir stays readable (B kept).
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-f4; mkworld $W
git clone -q --bare $W/up $W/remote2.git
A=$W/homes/A; B=$A/sub/B
wta add --store $W/stores/s.git --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $W/stores/s2.git --url $W/remote2.git --home-id B --path $B/repo --home $B >/dev/null
echo "B's uncommitted work" > $B/repo/work.txt
[ "${CONTROL:-}" = 1 ] || chmod 000 $A/sub
ANN=$(wta close-out --home $A)
echo "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (worktree|branch|record|directory|kept|store|note)'
D=$(echo "$ANN" | jf 'd["result"]["plan"]')
wta close-out --home $A --yes --plan $D | jf '(d["outcome"],[(c["id"],c.get("detail","")[:150]) for c in d["cases"]])'
chmod 755 $A/sub 2>/dev/null
LEFT=$(ls -d $W/homes/.A.wta-deleting-* 2>/dev/null)
echo "after the act: B's worktree is at: $(ls -d $B/repo $LEFT/sub/B/repo 2>/dev/null)"
# the agent re-runs close-out --home A (G5): the leftover is announced as one directory and removed
ANN=$(wta close-out --home $A); echo "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (directory|kept)'
wta close-out --home $A --yes --plan $(echo "$ANN" | jf 'd["result"]["plan"]') | jf '("re-run:", d["outcome"])'
if [ ! -e $B/repo ] && [ -z "$(find $W/homes -path '*sub/B/repo/work.txt' 2>/dev/null)" ]; then
  echo "BUG: nested home B's worktree ($B/repo, store s2), never announced, was deleted with home A"
  echo "  s2 still registers it: $(git --git-dir=$W/stores/s2.git worktree list | tail -1)"; exit 1; fi
echo ok; exit 0
