#!/bin/bash
# G5: a killed act cannot be re-run to completion when the worktree holds its own project home.
# close-out --worktree A/repo, where A/repo/.skill-manager is a skill-manager home layout (the normal
# project-home layout; exempt as "that worktree's own home", plan.py:189-190). kill -9 right after the
# rename aside (WTA_TEST_KILL_AFTER_RENAME=0). The re-run announces the leftover
# .repo.wta-deleting-*, but the exemption is keyed on the registered path A/repo/.skill-manager, not
# the leftover's .skill-manager, so the guard refuses WTA-HOME-NESTED on every re-run: the act can
# never be finished, and the registration and leftover stay.
# CONTROL=1: no kill -> the act completes (exit 0). Exit 1 = the re-run cannot complete.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e4; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
mkdir -p $A/repo/.skill-manager/installed $A/repo/.skill-manager/skills
ANN=$(wta close-out --worktree $A/repo); D=$(printf '%s\n' "$ANN" | jf 'd["result"]["plan"]')
if [ "${CONTROL:-}" = 1 ]; then
  wta close-out --worktree $A/repo --yes --plan $D | jf 'd["outcome"]'
else
  WTA_TEST_KILL_AFTER_RENAME=0 wta close-out --worktree $A/repo --yes --plan $D >/dev/null; echo "act killed (rc=$?)"
  ls -a $A | grep wta-deleting
  echo "re-run:"; announce_act close-out --worktree $A/repo
fi
if ls -a $A | grep -q wta-deleting || [ -e $A/repo ] || ls $ST/worktrees 2>/dev/null | grep -q .; then
  echo "BUG: the killed close-out cannot be completed: leftover/registration remain"; ls -a $A; ls $ST/worktrees 2>/dev/null; exit 1; fi
echo ok; exit 0
