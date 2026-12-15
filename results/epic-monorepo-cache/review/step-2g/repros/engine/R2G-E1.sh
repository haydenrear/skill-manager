#!/bin/bash
# G2: a worktree's own <worktree>/.skill-manager is exempted as "that worktree's home" (plan.py:190,
# :659), but _walk stops descending at ANY home layout (plan.py:595-598). So everything inside the
# exempt .skill-manager is invisible: a worktree of ANOTHER home (B, its own record and namespace)
# checked out there is never seen, and close-out --worktree A/repo deletes it with B's uncommitted work.
# CONTROL=1: the same layout without installed/ + skills/ at .skill-manager -> refused WTA-HOME-NESTED.
# VERB overrides (default: close-out --worktree A/repo). Exit 1 = B's worktree deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e1; mkworld $W
ST=$W/stores/s.git; ST2=$W/stores/t.git
A=$W/homes/A; SM=$A/repo/.skill-manager
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" != 1 ]; then mkdir -p $SM/installed $SM/skills; fi
wta add --store $ST2 --url $W/remote.git --home-id B --path $SM/skills/unit --home $W/homes/B >/dev/null
echo "B's uncommitted work" > $SM/skills/unit/work.txt
VERB=(${VERB:-close-out --worktree $A/repo})
announce_act "${VERB[@]}"
if [ ! -e $SM/skills/unit/work.txt ]; then
  echo "BUG: home B's worktree inside A/repo/.skill-manager was deleted without refusal"; exit 1; fi
echo ok; exit 0
