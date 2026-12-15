#!/bin/bash
# Low: _rmtree's retry chmods a directory OUTSIDE its target. onexc makes os.path.dirname(path)
# writable (plan.py:917-921); when the failing path is the target itself (the _leftover step removes
# a .<name>.wta-deleting-* in place, no rename, plan.py:1050-1051), that dirname is the target's
# PARENT -- here the home directory A, which its owner made read-only (0555). The act silently turns
# on u+w on A, which is neither announced nor part of the plan.
# Setup: kill a close-out --worktree right after its rename (G5 hook), chmod 0555 A, re-run.
# CONTROL=1: A left 0755 (nothing to change). Exit 1 = A's mode was changed by wta.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e5; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
D=$(wta close-out --worktree $A/repo | jf 'd["result"]["plan"]')
WTA_TEST_KILL_AFTER_RENAME=0 wta close-out --worktree $A/repo --yes --plan $D >/dev/null
[ "${CONTROL:-}" = 1 ] || chmod 0555 $A
BEFORE=$(stat -f %Lp $A)
announce_act close-out --worktree $A/repo
AFTER=$(stat -f %Lp $A); chmod 0755 $A
echo "mode of A: before $BEFORE, after $AFTER"
if [ "$BEFORE" != "$AFTER" ]; then echo "BUG: wta changed the mode of $A (outside every announced item)"; exit 1; fi
echo ok; exit 0
