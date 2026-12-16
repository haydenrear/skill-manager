#!/bin/bash
# G1: a submodule's own git dir (its branches, its commits) is deleted without being named.
# inventory (plan.py:764-789) never descends into a `.git` directory, and a `.git` FILE that does
# not point at `<store>/worktrees/<id>` becomes a "gitlink" item carrying only `git status` of
# its HEAD (plan.py:836-840). A submodule's git dir lives in `<parent .git>/modules/<name>` (for a
# linked worktree: `<store>/worktrees/<id>/modules/<name>`, removed by `_rmtree(admin)`,
# plan.py:1243-1244). Its local branches -- unpushed work -- are never listed, so a commit on a
# submodule branch that is not checked out is deleted while the announcement names only the
# submodule's detached tip.
#   VARIANT=wt   (default) the submodule is in the target worktree A/repo (git dir in the store's admin dir)
#   VARIANT=nested       the submodule is in a plain repository A/repo/vendor/lib inside the target
# CONTROL=1: same layout, the commit is made on the submodule's checked-out HEAD instead of a
# side branch (so the announcement names it as the gitlink's tip) -> exit 0.
# Exit 1 = a commit that existed only in the submodule's git dir was deleted and appeared nowhere in
# the confirmed announcement.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e1-${VARIANT:-wt}${CONTROL:-}; mkworld $W
git init -q -b main $W/subup && echo s > $W/subup/s && git -C $W/subup add s && git -C $W/subup commit -qm S
ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${VARIANT:-wt}" = nested ]; then P=$A/repo/vendor/lib; git clone -q $W/up $P; else P=$A/repo; fi
git -C $P -c protocol.file.allow=always submodule add -q $W/subup sub >/dev/null 2>&1
git -C $P commit -qm "add sub"
SUB=$P/sub
if [ "${CONTROL:-}" = 1 ]; then
  echo work > $SUB/w; git -C $SUB add w; git -C $SUB commit -qm work   # on the checked-out HEAD
else
  git -C $SUB switch -q -c feat; echo work > $SUB/w; git -C $SUB add w; git -C $SUB commit -qm work
  git -C $SUB switch -q --detach HEAD~1                                # back to the recorded commit
fi
WORK=$(git -C $SUB rev-parse feat 2>/dev/null || git -C $SUB rev-parse HEAD)
GD=$(git -C $SUB rev-parse --absolute-git-dir)
ANN=$(wta close-out --worktree $A/repo)
D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^  (worktree|branch|inside|    )'
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -d "$GD" ] && ! printf "%s\n" "$ANN" | grep -q "$WORK"; then
  echo "BUG: commit $WORK (only in $GD) was deleted; the confirmed announcement never names it"; exit 1; fi
echo ok; exit 0
