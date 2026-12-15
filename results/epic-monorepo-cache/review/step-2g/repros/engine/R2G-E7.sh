#!/bin/bash
# Ownership by location (R2F-E3 class, through _aside_of): home B's `remove` of its worktree at
# A/sub/repo is killed after the rename aside (its record's checkout already cleared). A's
# close-out --home then finds B's .repo.wta-deleting-* inside A; _aside_of (plan.py:626-630) matches
# it to B's registration, record_for() finds no record (cleared), so plan.py:760-764 + :795-799 plan
# B's registration in B's store as A's own worktree. A's announcement names it without its home, and
# A's act deletes B's registration -- the record names B, the location names A, and location wins.
# (No unconfirmed work is lost: B had confirmed that removal.)
# CONTROL=1: B's remove is not killed. Exit 1 = A's plan/act claims B's registration.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e7; mkworld $W
ST=$W/stores/s.git; T=$W/stores/t.git; A=$W/homes/A; B=$W/homes/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $T --url $W/remote.git --home-id B --path $A/sub/repo --home $B >/dev/null
D=$(wta remove --checkout $A/sub/repo | jf 'd["result"]["plan"]')
if [ "${CONTROL:-}" = 1 ]; then wta remove --checkout $A/sub/repo --yes --plan $D >/dev/null
else WTA_TEST_KILL_AFTER_RENAME=0 wta remove --checkout $A/sub/repo --yes --plan $D >/dev/null; fi
ANN=$(wta close-out --home $A)
CLAIM=$(printf '%s\n' "$ANN" | jf "[w['path'] for w in d['result']['delete']['worktrees'] if w['store'].endswith('t.git')]")
echo "A's announcement claims worktrees of B's store: $CLAIM"
announce_act close-out --home $A >/dev/null
if [ "$CLAIM" != "[]" ]; then echo "BUG: A's close-out claimed and deleted home B's registration in B's store"; exit 1; fi
echo ok; exit 0
