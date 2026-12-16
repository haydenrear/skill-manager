#!/bin/bash
# G1 (at its state) / ActRewalks: when `git status` fails in a nested repository, _git_state
# (plan.py:700-704) lists the item with counts None and status "git exited N: ..." -- a constant --
# and the verb proceeds. Here the nested clone's `.git/index` is mode 000 (a permission error; the
# walk never looks inside `.git`, so it is not WTA-DIR-UNREADABLE). An edit made after the
# announcement leaves the digest and the re-walk identical, and the confirm deletes it. The same
# blind spot covers a status that times out (timeout=120 -> "git exited 124").
# CONTROL=1: the index is readable -> the same edit refuses PLAN-CHANGED.
# Exit 1 = the act deleted a nested repository whose state it could not read, with an edit made
# after the announcement.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e11${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $N
[ "${CONTROL:-}" = 1 ] || chmod 000 $N/.git/index
trap 'chmod -R u+rwx $W 2>/dev/null' EXIT
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    (repo|store)'
echo "hours of new work" > $N/a                     # after the announcement
OUT=$(wta close-out --worktree $A/repo --yes --plan $D); printf "%s\n" "$OUT" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $N ]; then echo "BUG: nested repo with unreadable git state deleted with an edit made after the announcement"; exit 1; fi
echo ok; exit 0
