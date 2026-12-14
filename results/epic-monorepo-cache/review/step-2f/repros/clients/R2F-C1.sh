#!/usr/bin/env bash
# R2F-C1 (silent misreport, skt status): status says "information: no worktree announced (nothing a close-out
# would delete)" whenever the announcement's information.worktrees is empty -- it never looks at result.delete.
# The real engine (0132354d) gives information only for PRESENT worktree directories (plan.py:718-721,
# plan.show), and close-out --home always announces the home directory itself (plan.py:688). So a home with no
# present checkout (here: its one worktree's directory was removed; it also holds a file of the user's) is
# announced as "delete directory <home>", and status prints "nothing a close-out would delete".
# skt wta.py:1606-1617 (_information_block); classify :1351-1356 keeps only ann["information"], never ann's set.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients/lib/real.sh R2F-C1
mkup; H=$R/home; mkdir -p $R/stores
WTA add --store-root $R/stores --url $R/up --home-id H --path $H/skills/u1 --home $H >/dev/null
rm -rf $H/skills/u1; echo "my notes" > $H/notes.txt
WTA close-out --home $H | $PY -c 'import json,sys; r=json.load(sys.stdin)["result"]; print("engine announces delete.directories:", r["delete"]["directories"], "| information.worktrees:", r["information"]["worktrees"])'
out=$(cd $R && SKT status 2>&1 | grep '^worktrees'); echo "skt status: $out"
case "$out" in *"nothing a close-out would delete"*)
  echo "BUG: status says nothing a close-out would delete; the announced set deletes the home directory (and notes.txt in it)"; exit 1;; esac
