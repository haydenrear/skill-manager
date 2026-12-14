#!/bin/bash
# G5 + kill -9. `release --checkout P` orders the worktree step FIRST (plan.py:290-291), then the
# namespace branches and the record. A kill after the worktree step leaves the branches and the
# record, and re-running the same command refuses WTA-NOT-INSTALLED (the checkout it was found by
# is gone): the re-run neither announces nor deletes what is left. (The G5 test treats
# NOT-INSTALLED on re-run as "finished", and drives release only by --store --home-id.)
# Exit 1 = the re-run cannot finish the act.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e2; mkworld $W
ST=$W/stores/s.git
for h in A B; do wta add --store $ST --url $W/remote.git --home-id $h --path $W/homes/$h/repo --home $W/homes/$h >/dev/null; done
git --git-dir=$ST update-ref refs/heads/home/A/side refs/heads/home/A/main
ARGV=(release --checkout $W/homes/A/repo)
D=$(wta "${ARGV[@]}" | jf 'd["result"]["plan"]')
WTA_TEST_KILL_AT_STEP=1 uv run -q --project $C/wta wta "${ARGV[@]}" --yes --plan $D >/dev/null; echo "act exit=$? (137 = SIGKILL)"
AGAIN=$(wta "${ARGV[@]}")
echo "$AGAIN" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
LEFT=$(git --git-dir=$ST for-each-ref --format='%(refname)' refs/heads/home/A; ls $ST/wta/homes/A.json 2>/dev/null)
echo "left of home A: $LEFT"
if [ -n "$LEFT" ] && ! echo "$AGAIN" | grep -q '"announced"'; then
  echo "BUG: the killed release cannot be re-run: what is left is neither announced nor deleted"; exit 1; fi
echo ok; exit 0
