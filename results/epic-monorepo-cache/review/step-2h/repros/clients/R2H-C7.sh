#!/usr/bin/env bash
# R2H-C7 (acts without the epic agent's confirm; plugin skills/skt/src/skt/closeout.py print_plan
# `apply with: skt ticket closeout apply <id> --accept <digest>`, and apply() has no check of who or where):
# the ticket agent's rehearsal prints a runnable apply line for a plan that deletes its worktree (the next line
# says the ticket agent "never applies it"). Run as printed from the ticket worktree itself -- where the ticket
# agent is, not "the main working tree" the docs require -- it confirms wta's close-out and deletes the worktree.
# Only prose stands between the rehearsal and the deletion.
# CONTROL=1: the same line run from the main working tree (the epic agent's place): applying is allowed there.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/lib/co.sh R2H-C7${CONTROL:+-control}
co_new '{"push": false}'
co_plan > $R/plan.txt 2>&1; echo "plan exit $?"
grep -E '^apply with|never applies' $R/plan.txt
line=$(grep '^apply with:' $R/plan.txt | sed 's/^apply with: skt //')
[ -z "$line" ] && { echo "the rehearsal prints no apply line: fixed"; exit 0; }
where=$WT; [ -n "$CONTROL" ] && where=$REPO
(cd $where && eval "PYTHONPATH=$S/plugin/skills/skt/src $PY -c 'import sys; from skt.cli import main; sys.exit(main())' $line") > $R/apply.txt 2>&1; ac=$?
echo "apply run from $( [ -n "$CONTROL" ] && echo 'the main working tree' || echo 'the ticket worktree'): exit $ac"; tail -1 $R/apply.txt
if [ -z "$CONTROL" ] && [ $ac -eq 0 ] && [ ! -e $WT ]; then
  echo "BUG: the line printed by the ticket agent's rehearsal, run from the ticket worktree, deleted that worktree"; exit 1; fi
exit 0
