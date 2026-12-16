#!/bin/bash
# G1 / ActRewalks: work made after the announcement inside a listed nested repository is deleted
# because the item's state does not see it. _git_state (plan.py:696-723) digests only
# `git status --porcelain=v2 --branch --untracked-files=normal`:
#   MODE=untrackeddir (default) a NEW file inside an already-untracked directory: status still shows
#                     the one line `? notes/` (normal mode collapses the directory);
#   MODE=ignored      a new ignored file (`.env`, `*.local`): status never shows ignored files;
#   MODE=reedit       more edits to a file already modified: the v2 line carries the HEAD and index
#                     blob names, not the work tree's, so it is byte-identical.
# In each case the digest and the act's re-walk match the announcement, and the act deletes the new
# work. The nested repository is a plain clone inside home A's worktree A/repo.
# CONTROL=1: the same work written as a new top-level untracked file -> PLAN-CHANGED, nothing deleted.
# Exit 1 = the act deleted the nested repository with work written after the announcement.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e2-${MODE:-untrackeddir}${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $N
mkdir $N/notes; echo draft1 > $N/notes/one.md        # an untracked directory
printf '*.local\n' > $N/.git/info/exclude              # an ignore rule
echo edit1 >> $N/a                                     # a tracked file already modified
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    '
# --- after the announcement, before the confirm: new work in the nested repository
if [ "${CONTROL:-}" = 1 ]; then echo "hours of work" > $N/new-top.md
else case ${MODE:-untrackeddir} in
  untrackeddir) echo "hours of work" > $N/notes/two.md ;;
  ignored)      echo "SECRET=hours of work" > $N/creds.local ;;
  reedit)       echo "hours of work" >> $N/a ;;
esac; fi
OUT=$(wta close-out --worktree $A/repo --yes --plan $D); printf "%s\n" "$OUT" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $N ] && printf "%s\n" "$OUT" | jf 'd["outcome"]' | grep -q ok; then
  echo "BUG: work written after the announcement was deleted; the confirmed digest $D still matched"; exit 1; fi
echo ok; exit 0
