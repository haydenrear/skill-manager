#!/bin/bash
# G1 (commits only here): a branch step names only the branch tip. The commits its deletion takes
# from the branch's REFLOG are named only through a deleted worktree's only_here
# (only_here_worktree, plan.py:927-950, `name in deleted`), or a deleted store's. A verb that deletes
# namespace branches of a store that stays and deletes no worktree of it -- `release --store S
# --home-id A` after `wta remove` (the documented two-step), or with the worktree missing --
# computes no only-here set at all (plan_release, plan.py:559-566). `update-ref -d` drops the reflog
# with the ref, so a commit kept only by home/A/main's reflog goes, named nowhere.
# Layout: store S used by homes A and B (so it stays); A commits X, resets back (X only in the
# reflogs); `wta remove --checkout A/repo` (announces X: it was also in the worktree's HEAD reflog;
# the branch and its reflog are kept); then `wta release --store S --home-id A`.
# CONTROL=1: X stays the branch tip (named) -> exit 0.
# Exit 1 = after the release no ref or reflog of S reaches X and the release announcement never named it.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e5${CONTROL:-}; mkworld $W; ST=$W/stores/s.git; A=$W/homes/A; B=$W/homes/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $ST --url $W/remote.git --home-id B --path $B/repo --home $B >/dev/null
git -C $A/repo commit -q --allow-empty -m X; X=$(git -C $A/repo rev-parse HEAD)
[ "${CONTROL:-}" = 1 ] || git -C $A/repo reset -q --hard HEAD~1
ANN=$(wta remove --checkout $A/repo); wta remove --checkout $A/repo --yes --plan $(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]') >/dev/null
echo "after remove, X in the branch reflog: $(git --git-dir $ST reflog show refs/heads/home/A/main --format=%H | grep -c $X)"
ANN=$(wta release --store $ST --home-id A); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (branch|record|store|worktree)'
wta release --store $ST --home-id A --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
REACH=$( { git --git-dir $ST for-each-ref --contains $X; git --git-dir $ST reflog show --all --format=%H | grep $X; git -C $B/repo reflog show --all --format=%H | grep $X; } 2>/dev/null | wc -l | tr -d ' ')
if [ "$REACH" = 0 ] && ! printf "%s\n" "$ANN" | grep -q $X; then
  echo "BUG: commit $X (kept only by home/A/main's reflog) was deleted by release, never named"; exit 1; fi
echo ok; exit 0
