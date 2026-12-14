#!/bin/bash
# G2 + a permission error. A registration whose HEAD cannot be read (store.py:262-271: recorded in
# bad_refs, head=None) is never "in use" to _in_use (plan.py:143-145), and the planners refuse only
# unreadable NAMESPACE refs (_unreadable(st, ns)), not unreadable HEADs. Home B's worktree has
# home/A/side checked out; its HEAD file is unreadable. Release of A announces home/A/side for
# deletion instead of refusing or keeping it, and deletes it under B. Exit 1 = deleted under B.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e5; mkworld $W
ST=$W/stores/s.git
for h in A B; do wta add --store $ST --url $W/remote.git --home-id $h --path $W/homes/$h/repo --home $W/homes/$h >/dev/null; done
git --git-dir=$ST update-ref refs/heads/home/A/side refs/heads/home/A/main
git -C $W/homes/B/repo switch -q home/A/side
BH=$(git -C $W/homes/B/repo rev-parse --git-dir)/HEAD
chmod 000 $BH
D=$(wta release --store $ST --home-id A | jf 'd["result"]["plan"]')
wta release --store $ST --home-id A | jf 'd["result"]["text"]' | grep -E '^  (branch|kept)'
OUT=$(wta release --store $ST --home-id A --yes --plan $D); chmod 644 $BH
echo "$OUT" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if ! git --git-dir=$ST rev-parse -q --verify refs/heads/home/A/side >/dev/null; then
  echo "BUG: home/A/side deleted while home B's worktree has it checked out (HEAD unreadable)"; exit 1; fi
echo ok; exit 0
