#!/bin/bash
# G1: refs that hold work but that the announcement never reads are deleted unnamed.
#   MODE=wtref (default) a per-worktree ref (`refs/worktree/<x>`, kept in <store>/worktrees/<id>/refs)
#     of the TARGET worktree: _rmtree(admin) (plan.py:1243-1244) removes the admin dir and every ref
#     in it; the plan names only the worktree's branch, and _read_refs reads only <common>/refs.
#   MODE=stash  older stash entries of a nested repository: only `refs/stash` (stash@{0}) is listed
#     (_deletable_refs, plan.py:253); stash@{1..n} live only in logs/refs/stash and go unnamed.
# CONTROL=1: the same work is kept on a branch (wtref: refs/heads/home/A/saved in the store,
#   which the close-out does not touch; stash: a branch in the nested repository, which is listed).
# Exit 1 = the commit is no longer reachable from any ref or reflog and its sha appears nowhere in
# the confirmed announcement.
set -u; . "$(dirname "$0")/env.sh"
M=${MODE:-wtref}; W=$S/w-e7-$M${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ $M = wtref ]; then
  R=$A/repo; GDIR=$ST
  echo w > $R/w; git -C $R add w; git -C $R commit -qm saved; X=$(git -C $R rev-parse HEAD)
  if [ "${CONTROL:-}" = 1 ]; then git -C $R branch home/A/saved $X; else git -C $R update-ref refs/worktree/saved $X; fi
  git -C $R reset -q --hard HEAD~1
else
  R=$N; git clone -q $W/up $N; GDIR=$N/.git
  echo one >> $N/a; git -C $N stash -q; X=$(git -C $N rev-parse stash@{0})
  if [ "${CONTROL:-}" = 1 ]; then git -C $N branch saved $X; fi
  echo two >> $N/a; git -C $N stash -q
fi
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
REACH=$( [ -d $GDIR ] && git --git-dir $GDIR for-each-ref --contains $X 2>/dev/null | wc -l | tr -d ' ' || echo 0)
NAMED=$(printf "%s\n" "$ANN" | grep -c $X)
echo "commit $X: reachable from $REACH refs after the act; named $NAMED times in the announcement"
if [ "$REACH" = 0 ] && [ "$NAMED" = 0 ]; then echo "BUG: work held by an unlisted ref was deleted unnamed"; exit 1; fi
echo ok; exit 0
