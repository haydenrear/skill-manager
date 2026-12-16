#!/bin/bash
# G1 (at its state), misclassification: inventory's bare test `_is_bare` (plan.py:598, used first at
# :772) is "a HEAD file and objects/ and refs/ directories". A nested repository whose WORK TREE has
# those three names at its top (e.g. a project that tracks a git fixture or a cache layout) is listed
# as `store ...: 0 refs` -- read from its work-tree refs/ dir -- and the walk stops there. Its real
# branch, its uncommitted change and anything nested below it are never listed; the confirm deletes them.
# CONTROL=1: the same repository without the HEAD file -> listed as a repository with "1 uncommitted".
# Exit 1 = the repository was deleted while the announcement listed it as an empty store.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e9${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; F=$A/repo/vendor/fx
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $F; mkdir -p $F/objects $F/refs; [ "${CONTROL:-}" = 1 ] || touch $F/HEAD
echo "uncommitted work" >> $F/a
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
ITEM=$(printf "%s\n" "$ANN" | jf '[(i["kind"],i.get("changes")) for x in d["result"]["inside"] for i in x["items"] if i["path"].endswith("/fx")]'); echo "fx listed as: $ITEM"
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $F ] && [ "$ITEM" != "[('repository', 1)]" ]; then echo "BUG: fx's uncommitted change deleted; it was announced as an empty store"; exit 1; fi
echo ok; exit 0
