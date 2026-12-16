#!/bin/bash
# G1 at its state, store users: `remove --checkout C` of a repository's main worktree deletes C/.git,
# and with it each linked worktree's admin dir C/.git/worktrees/<id> -- that worktree's INDEX
# (staged changes) included. store_states[].users (store_state, plan.py:1226-1233; inventory's users
# :1057-1064) carries path, branch, tip and present/missing only; no git state of the user. Content
# staged in user X and differing from X's work tree (git add, then edit again) is deleted, unnamed;
# its blob lived only in C/.git/objects. (X's work-tree files stay on disk.)
# CONTROL=1: X's change is in the work tree only (nothing staged) -> nothing of X is lost.
# Exit 1 = after the act, the staged version exists nowhere and the announcement never described X's state.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e9${CONTROL:-}; mkworld $W; CC=$W/C; X=$W/X
git clone -q $W/remote.git $CC; git -C $CC worktree add -q -b side $X
if [ "${CONTROL:-}" = 1 ]; then echo "work tree only" > $X/a
else echo "staged version: the good one" > $X/a; git -C $X add a; echo "later scratch edit" > $X/a; fi
echo "X before: $(git -C $X status --porcelain | tr '\n' ' ')"
ANN=$(wta remove --checkout $CC); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["store_states"]'
wta remove --checkout $CC --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
FOUND=$(grep -rl "the good one" $W 2>/dev/null | wc -l | tr -d ' ')
DESCRIBED=$(printf "%s\n" "$ANN" | jf '[u for s in d["result"]["store_states"] for u in s["users"] if "changes" in u or "status" in u]')
if [ "${CONTROL:-}" != 1 ] && [ ! -e $CC ] && [ "$FOUND" = 0 ] && [ "$DESCRIBED" = "[]" ]; then
  echo "BUG: X's staged version was deleted with C/.git; the announcement never described X's state"; exit 1; fi
echo ok; exit 0
