#!/bin/bash
# G1 "every home named": a home inside the deleted directory that is known only by a record in a
# store the walk does not reach is not listed. inventory finds homes by layout, descriptor, marker,
# or a record in a store in `reach` (plan.py:809-817), and `reach` holds only the plan's locks and
# stores of git entries met inside the root. Home B (directory A/sub/B, no layout/descriptor and no
# marker -- write_home_marker skips a home directory that did not exist at `wta add` time, ops.py:385,
# and every home made before MRC-56 has none) has its worktree and record in store S2 outside A.
# `close-out --home A` deletes A/sub/B without naming home B; S2's record of B is left dangling.
# CONTROL=1: B's worktree sits inside A/sub/B, so S2 is reached and B is listed ("record in S2").
# Exit 1 = A/sub/B deleted and the announcement never names it as a home.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e4${CONTROL:-}; mkworld $W
A=$W/homes/A; B=$A/sub/B; S1=$W/stores/s1.git; S2=$W/stores/s2.git
wta add --store $S1 --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" = 1 ]; then WT=$B/repo; else WT=$W/elsewhere/B-repo; fi
wta add --store $S2 --url $W/remote.git --home-id B --path $WT --home $B >/dev/null   # B's dir may not exist yet
mkdir -p $B; echo "B's settings" > $B/settings.json; rm -f $B/.wta-home.json
python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["home"])' $S2/wta/homes/B.json
ANN=$(wta close-out --home $A); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (inside|directory)|^    '
NAMED=$(printf "%s\n" "$ANN" | jf '[i for x in d["result"]["inside"] for i in x["items"] if i["kind"]=="home" and i["path"].endswith("/sub/B")]')
wta close-out --home $A --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $B ] && [ "$NAMED" = "[]" ]; then echo "BUG: home B ($B, recorded in $S2) deleted, never named as a home"; exit 1; fi
echo ok; exit 0
