#!/bin/bash
# G1 (commits only here, completeness): the engine sets GIT_NO_REPLACE_OBJECTS (git.py:48-50) so a
# refs/replace/* object cannot hide history, but a `<git dir>/info/grafts` file (deprecated, still
# honoured by git 2.54, and NOT disabled by GIT_NO_REPLACE_OBJECTS) rewrites parents the same way.
# _rev_list (plan.py:877-892) then stops at the grafted parent: a local commit below a grafted one
# is neither counted nor named, and the act deletes it. (A hand-written `<git dir>/shallow` does the
# same.) The git hint on stderr is not one of _SKIPPED (plan.py:753).
# Layout: nested clone N inside worktree A/repo; local commits c1 <- c2 on main; grafts says c2's
# parent is origin/main. CONTROL=1: no grafts file.
# Exit 1 = c1 was deleted and the confirmed announcement never names it.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e2${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/remote.git $N
git -C $N commit -q --allow-empty -m c1; C1=$(git -C $N rev-parse HEAD)
git -C $N commit -q --allow-empty -m c2; C2=$(git -C $N rev-parse HEAD)
git -C $N reflog expire --expire=now --all
[ "${CONTROL:-}" = 1 ] || echo "$C2 $(git -C $N rev-parse origin/main)" > $N/.git/info/grafts
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E 'only here|repository' | head -3
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $N ] && ! printf "%s\n" "$ANN" | grep -q $C1; then
  echo "BUG: local commit $C1 (below a grafted parent) deleted, never named"; exit 1; fi
echo ok; exit 0
