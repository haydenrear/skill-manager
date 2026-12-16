#!/bin/bash
# G1 (at its state), asymmetry: the TARGET worktree's own state is not in the digest. A worktree a
# verb deletes is announced as {path, store, id, main, state} (plan.py:183), its git status only as
# "information" (_info, plan.py:1050); inventory skips the root itself (plan.py:769-771) and the
# re-walk drops rel "." (plan.py:1198). So a commit-less change in A/repo after the announcement
# (here: a new untracked file) is deleted by the confirm. The SAME change one level down, in a
# nested repository, is digested and refuses PLAN-CHANGED -- that is the CONTROL.
# CONTROL=1: the new file goes into a nested clone A/repo/vendor/lib instead -> PLAN-CHANGED.
# Exit 1 = A/repo deleted with a file written after the announcement.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e3${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $A/repo/vendor/lib
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
if [ "${CONTROL:-}" = 1 ]; then echo "work" > $A/repo/vendor/lib/new.md; else echo "work" > $A/repo/new.md; fi
OUT=$(wta close-out --worktree $A/repo --yes --plan $D); printf "%s\n" "$OUT" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $A/repo ]; then echo "BUG: A/repo deleted with new.md, written after the announcement"; exit 1; fi
echo ok; exit 0
