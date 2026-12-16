#!/bin/bash
# G3/G2: a store that lies inside a directory a verb removes is deleted without asking who holds it.
# _walk records bare repositories (h.bares) and repositories (h.repos), but _foreign (plan.py:640-692)
# never looks at either: only plan_close_out_home checks an inside store's registrations
# (STORE_HAS_DEPENDENTS, :829-833). So for close-out --worktree / remove / release, store T inside
# A/repo goes with A/repo although home B has a worktree of it outside A: B's branch (only in T) and
# its commits are deleted, B's checkout is left an orphan.
# CONTROL=1: T outside A/repo (same homes and worktrees) -> B untouched. Exit 1 = B's store deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e3; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; B=$W/homes/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" = 1 ]; then T=$W/stores/t.git; else T=$A/repo/vendor/t.git; fi
wta add --store $T --url $W/remote.git --home-id B --path $B/repo --home $B >/dev/null
echo "B's work" > $B/repo/work.txt; git -C $B/repo add work.txt; git -C $B/repo commit -qm "B's commit"
SHA=$(git -C $B/repo rev-parse HEAD)
VERB=(${VERB:-close-out --worktree $A/repo})
announce_act "${VERB[@]}"
if ! git --git-dir $T cat-file -e $SHA 2>/dev/null; then
  echo "BUG: store $T, holding home B's worktree and commit $SHA, was deleted by A's verb"
  git -C $B/repo status 2>&1 | head -1; exit 1; fi
echo ok; exit 0
