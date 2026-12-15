#!/bin/bash
# G2 on case-insensitive APFS: home B's worktree is registered at a path that differs from the walked
# path only in letter case (B was added via .../HOMES/A/sub/B/repo; A is closed out via .../homes/A).
# _foreign compares norm(reg.path) == norm(c) (realpath keeps the typed case), so B's worktree is not
# "here"; then os.path.lexists(reg.path) is True (same directory) and it is skipped as "a copy of a
# worktree that is still at its own path" (plan.py:666-668; planner :766-770 even announces it as a
# copy, "its store untouched"). The act deletes B's checkout and its uncommitted work.
# CONTROL=1: B added with the same case -> refused WTA-HOME-NESTED. Exit 1 = B's work deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e2; mkworld $W
ST=$W/stores/s.git; ST2=$W/stores/t.git
A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" = 1 ]; then BA=$A; else BA=$W/HOMES/A; fi
wta add --store $ST2 --url $W/remote.git --home-id B --path $BA/sub/B/repo --home $W/homes/B >/dev/null
echo "B's uncommitted work" > $A/sub/B/repo/work.txt
VERB=(${VERB:-close-out --home $A})
announce_act "${VERB[@]}"
if [ ! -e $A/sub/B/repo/work.txt ]; then
  echo "BUG: home B's worktree (registered with different letter case) deleted inside A"; exit 1; fi
echo ok; exit 0
