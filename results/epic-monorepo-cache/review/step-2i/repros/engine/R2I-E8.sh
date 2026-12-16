#!/bin/bash
# G1 at its state (git's view), low: every status and diff the engine reads carries the pathspec
# `:(exclude,glob)**/wta.lock` (_NOT_THE_LOCK, plan.py:155, used at :778-787, :799-800), meant for the
# engine's own lock file in a bare store inside a work tree. It hides EVERY file named wta.lock at
# any depth -- untracked, or tracked and modified -- although `git status` reports it. A wta.lock
# written (or edited, if tracked) after the announcement is not PLAN-CHANGED and is deleted unnamed.
# Layout: worktree A/repo (the target itself). CONTROL=1: the file is named wta.lock.txt.
# Exit 1 = the confirm deleted A/repo, and the new file, although git reported it.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e8${CONTROL:-}; mkworld $W; ST=$W/stores/s.git; A=$W/homes/A; R=$A/repo
wta add --store $ST --url $W/remote.git --home-id A --path $R --home $A >/dev/null
F=notes/wta.lock; [ "${CONTROL:-}" = 1 ] && F=notes/wta.lock.txt
ANN=$(wta close-out --worktree $R); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
mkdir -p $R/notes; echo "a day of notes" > $R/$F                # after the announcement
echo "git status: $(git -C $R status --porcelain -uall | tr '\n' ' ')"
wta close-out --worktree $R --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $R ]; then echo "BUG: $F (reported by git status, written after the announcement) deleted, never named"; exit 1; fi
echo ok; exit 0
