#!/bin/bash
# close-out acts store by store (refs, registrations, records) and moves the HOME last, outside
# any journal and with no rollback. If that last rename fails, the checkouts left in the home
# point at registrations that are now in the trash: git no longer works in them, the records
# are gone, and the next run cannot finish (no journal). Trigger: a --trash-root inside the
# home spelled through a symlink (/tmp -> /private/tmp): Trash.check compares the unresolved
# root with the resolved home, so its "trash root inside what is deleted" refusal is skipped.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e2; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt --home $R/H >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt --home $R/H2 >/dev/null
echo "work in progress, staged" > H/wt/notes.txt; git -C H/wt add notes.txt; git -C H/wt commit -q -m wip; git -C H/wt push -q $R/up HEAD:refs/heads/h1
ALIAS=${R/#\/private/}   # the same directory, spelled /tmp/... (a symlink on macOS)
echo "--- control: trash root inside the home, spelled resolved:"
wta close-out --home $R/H --trash-root $R/H/tr | j
echo "--- same, spelled through the /tmp symlink:"
wta close-out --home $R/H --trash-root $ALIAS/H/tr | j
echo "--- state after:"
ls -d $R/H/wt && (git -C $R/H/wt status --short 2>&1 | head -2)
git -C $R/H/wt rev-parse HEAD >/dev/null 2>&1 || { echo "LOST: $R/H/wt is still on disk but no longer a git checkout (its registration was moved to the trash before the home move failed)"; wta list --store $R/stores/*.git | j; exit 1; }
