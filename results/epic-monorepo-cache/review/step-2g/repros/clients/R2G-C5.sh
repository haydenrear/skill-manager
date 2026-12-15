#!/usr/bin/env bash
# R2G-C5 (confirm command printed after a refusal; plugin skills/skt/src/skt/closeout.py:1063 remaining_commands +
# :1100-1103): when the worktree close-out's confirm is refused (WTA-HOME-NESTED here; likewise any wta refusal or
# error, or a home close-out step that fails at apply), apply prints "Left to run ... once the cause is dealt with:"
# followed by `wta close-out --worktree <wt> --yes --plan <the old digest>`. Run by hand once the child is gone, that
# confirm deletes the worktree with no re-plan and no home close-out -- what the protocol reserves for apply.
# Here another process makes a nested home between apply's drift check and its confirm (the fake skill-manager's
# third call, i.e. the home close-out step).
# CONTROL=1: nothing appears: apply succeeds and prints no confirm command.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C5
printf 'build/\n' >> $REPO/.git/info/exclude
co_new '{"push": false}'; co_plan >/dev/null || { echo "plan not ready"; exit 2; }
if [ -z "$CONTROL" ]; then printf '#!/bin/bash\nmkdir -p %s/build/child/installed %s/build/child/skills\n' $WT $WT > $SMSTATE/hook-3; chmod +x $SMSTATE/hook-3; fi
co_apply > $R/apply.txt 2>&1; ac=$?; grep -E 'STOPPED|Left to run|--yes --plan' $R/apply.txt | cut -c1-220
line=$(grep -A3 'Left to run' $R/apply.txt | grep -- 'wta close-out .*--yes --plan' | head -1)
if [ -n "$line" ]; then
  rm -rf $WT/build/child   # "once the cause is dealt with"
  cmd=$(echo "$line" | sed -E 's/^ *\(cd [^&]*&& wta (.*)\)$/\1/')
  (cd $REPO && PYTHONPATH=$SKT_WTA/src $PY -m wta $cmd) | $PY -c 'import json,sys; d=json.load(sys.stdin); print("the printed confirm, run by hand:", d["outcome"])'
  echo "worktree now: $([ -e $WT ] && echo present || echo deleted)"
  echo "BUG: after a refusal (apply exit $ac) skt printed a runnable wta --yes --plan confirm"; exit 1; fi
exit 0
