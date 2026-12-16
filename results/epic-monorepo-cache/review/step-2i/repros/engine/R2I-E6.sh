#!/bin/bash
# Needless refusal / cannot finish: a `.git` FILE inside a deleted directory whose gitdir is missing
# and is not `<store>/worktrees/<id>` (a submodule checkout copied out of its superproject, or whose
# superproject's `.git/modules/<name>` was removed) becomes a "gitlink"; _git_state's `git status`
# exits 128 "not a git repository" and _g raises _Unread (plan.py:1106-1114, :766), so the verb refuses
# WTA-DIR-UNREADABLE "cannot be read" although every directory is readable. Every re-run refuses the
# same way; only deleting the `.git` file by hand unblocks it. The same dangling `.git` file pointing
# at `<x>/worktrees/<id>` is listed as an orphan and deleted (plan.py:1117-1124) -- the asymmetry.
# CONTROL=1: the dangling .git names /nonexistent/s.git/worktrees/copied (an orphan) -> announced.
# Exit 1 = the announcement is refused WTA-DIR-UNREADABLE for a fully readable directory.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e6${CONTROL:-}; mkworld $W; ST=$W/stores/s.git; A=$W/homes/A
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
P=$A/repo/vendor/copied; mkdir -p $P; echo hi > $P/f
if [ "${CONTROL:-}" = 1 ]; then echo "gitdir: /nonexistent/s.git/worktrees/copied" > $P/.git
else echo "gitdir: /nonexistent/super/.git/modules/copied" > $P/.git; fi
OUT=$(wta close-out --worktree $A/repo); printf "%s\n" "$OUT" | jf '(d["outcome"],[(c["id"],c.get("detail","")[:140]) for c in d["cases"]])'
if printf "%s\n" "$OUT" | jf '[c["id"] for c in d["cases"]]' | grep -q DIR-UNREADABLE; then
  echo "BUG: refused WTA-DIR-UNREADABLE; nothing under $A/repo is unreadable"; exit 1; fi
echo ok; exit 0
