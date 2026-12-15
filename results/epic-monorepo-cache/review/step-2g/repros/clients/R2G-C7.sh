#!/usr/bin/env bash
# R2G-C7 (protocol/doc; plugin skills/skt/src/skt/closeout.py:518-519 announce_worktree, :874-881 print_plan):
# the REHEARSAL -- what a ticket or close-out agent runs and hands back, and which the protocol says never confirms --
# prints the step as `wta close-out --worktree <wt> --yes --plan <digest>` and ends wta's block with "To delete exactly
# this set, run: wta close-out ... --yes --plan <digest>". Run as printed, it deletes the worktree at once: no
# epic agent, no fingerprint re-check, no home close-out step.
# CONTROL=1: the same plan with close_worktree false: no confirm line is printed.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C7
extra=; [ -n "$CONTROL" ] && extra=', "close_worktree": false'
co_new "{\"push\": false$extra}"; co_plan > $R/plan.txt || { echo "plan not ready"; exit 2; }
line=$(grep -A1 'To delete exactly this set, run:' $R/plan.txt | tail -1 | sed -E 's/^ *\| *//; s/ +\(skt ticket closeout apply\)$//')
grep -n -- '--yes --plan' $R/plan.txt | cut -c1-200
if [ -n "$line" ]; then
  (cd $WT && PYTHONPATH=$SKT_WTA/src $PY -m wta ${line#wta }) | $PY -c 'import json,sys; print("ran the rehearsal'"'"'s line:", json.load(sys.stdin)["outcome"])'
  echo "worktree now: $([ -e $WT ] && echo present || echo deleted)"
  echo "BUG: the rehearsal handed the non-applying agent a runnable wta confirm"; exit 1; fi
exit 0
