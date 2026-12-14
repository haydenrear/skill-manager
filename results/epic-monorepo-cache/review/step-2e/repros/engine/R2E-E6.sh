#!/bin/bash
# G5 + kill -9. _remove_dir (plan.py:528-538) renames a directory aside to
# .<name>.wta-deleting-<pid>-<hex> and then rmtree's it. A kill between the two leaves the whole
# store (or home) at that hidden name. The re-run finds its path gone, so the re-run announces only
# the rest and answers ok; nothing in wta ever names or removes the .wta-deleting directory.
# Exit 1 = the act "completed" with the full home still on disk, unannounced.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e6; mkworld $W
ST=$W/stores/s.git
wta add --store $ST --url $W/remote.git --home-id A --path $W/homes/A/repo --home $W/homes/A >/dev/null
dd if=/dev/zero of=$W/homes/A/big bs=1m count=5 2>/dev/null
ARGV=(close-out --home $W/homes/A)
D=$(wta "${ARGV[@]}" | jf 'd["result"]["plan"]')
uv run -q --project $C/wta python $S/repros/R2E-E6.py "${ARGV[@]}" --yes --plan $D >/dev/null; echo "act exit=$?"
A2=$(wta "${ARGV[@]}"); echo "$A2" | jf '(d["outcome"], d["result"]["delete"])'
wta "${ARGV[@]}" --yes --plan $(echo "$A2" | jf 'd["result"]["plan"]') | jf '("re-run act:", d["outcome"])'
LEFT=$(ls -d $W/homes/.A.wta-deleting-* $W/stores/.s.git.wta-deleting-* 2>/dev/null)
if [ -n "$LEFT" ]; then echo "BUG: left forever, never announced: $LEFT ($(du -sh $LEFT | cut -f1))"; exit 1; fi
echo ok; exit 0
