#!/bin/bash
# G2 ("a home a wta record names" is another home): the record check in _foreign
# (plan.py:681-691) only reads records of stores already in the cache -- the plan's locked stores and
# stores of worktrees found INSIDE the directory. Home B's directory lies inside A (A/sub/B, B's own
# files, no installed/+skills/ layout yet), B's record names it (`--home A/sub/B`), but B's worktree
# and store are outside A. Nothing leads the walk to B's store, so close-out --home A announces only
# "directory A" and deletes B's home with B's files.
# CONTROL=1: B's worktree inside its home (A/sub/B/repo) -> refused WTA-HOME-NESTED.
# Exit 1 = B's home directory deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e8; mkworld $W
ST=$W/stores/s.git; T=$W/stores/t.git; A=$W/homes/A; B=$A/sub/B
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
if [ "${CONTROL:-}" = 1 ]; then BP=$B/repo; else BP=$W/worktrees/B-repo; fi
mkdir -p $B; echo "B's config, not in git" > $B/policy.toml
wta add --store $T --url $W/remote.git --home-id B --path $BP --home $B >/dev/null
VERB=(${VERB:-close-out --home $A})
announce_act "${VERB[@]}"
if [ ! -e $B/policy.toml ]; then echo "BUG: home B ($B), named by B's record, deleted with A"; exit 1; fi
echo ok; exit 0
