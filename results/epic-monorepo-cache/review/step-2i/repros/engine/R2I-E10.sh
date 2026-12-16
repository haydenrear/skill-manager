#!/bin/bash
# G1 (commits only here) under a permission error: an unreadable reflog FILE is skipped by git in
# silence -- `git reflog show --all` exits 0 with nothing on stderr -- so _reflogs_in (plan.py:839-848)
# returns no entries for it and _g's _SKIPPED check (:753, :765) has nothing to match. _readable
# (:957-964) reads only DIRECTORIES inside `.git`, so no WTA-DIR-UNREADABLE either. A commit kept only
# by that reflog is not counted, not named, and deleted. (A file wta cannot read inside a git dir is
# what "unreadable .git internals" was meant to refuse.)
# Layout: nested clone N inside worktree A/repo; commit X, then `reset --hard HEAD~1` (X only in the
# HEAD and main reflogs); both reflog files mode 000 (e.g. written by `sudo git` under umask 077).
# CONTROL=1: the reflogs stay readable -> X is named (only here).
# Exit 1 = N was deleted and X appeared nowhere in the confirmed announcement.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e10${CONTROL:-}; mkworld $W; ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
trap 'chmod -R u+rwx $W 2>/dev/null' EXIT
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $N; git -C $N commit -q --allow-empty -m X; X=$(git -C $N rev-parse HEAD); git -C $N reset -q --hard HEAD~1
[ "${CONTROL:-}" = 1 ] || chmod 000 $N/.git/logs/HEAD $N/.git/logs/refs/heads/main
ANN=$(wta close-out --worktree $A/repo); printf "%s\n" "$ANN" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    repository'
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $N ] && ! printf "%s\n" "$ANN" | grep -q $X; then
  echo "BUG: commit $X (only in an unreadable reflog) deleted, never named, no refusal"; exit 1; fi
echo ok; exit 0
