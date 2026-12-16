#!/usr/bin/env bash
# R2G-C3 (hang; plugin skills/skt/src/skt/closeout.py:88-91 _run, used by precheck :573 ls-remote and the push
# rehearsal :657): MRC-55 says "Nothing here waits on a prompt: every command runs with no stdin". But git asks for
# credentials on /dev/tty, not stdin, and _run neither sets GIT_TERMINAL_PROMPT=0 nor starts a new session (skt's wta
# client does, wta.py:1006). Run under a terminal, `skt ticket closeout plan` for a ticket whose origin needs
# credentials waits on "Username for ..." forever (here killed after 20s).
# CONTROL=1: the same with GIT_TERMINAL_PROMPT=0 exported: the plan returns at once (blocked, not hung).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C3
[ -n "$CONTROL" ] && export GIT_TERMINAL_PROMPT=0
$PY $S/lib/auth401.py > $R/port & SRV=$!; trap 'kill $SRV 2>/dev/null' EXIT; sleep 1; PORT=$(cat $R/port)
git -C $REPO remote set-url origin http://127.0.0.1:$PORT/r.git
co_new '{}'
script -q /dev/null bash -c "cd $WT && PYTHONPATH=$S/plugin/skills/skt/src timeout 20 $PY -c 'import sys; from skt.cli import main; sys.exit(main())' ticket closeout plan $ID" > $R/out 2>&1 < /dev/null; rc=$?
echo "plan under a pty: exit $rc"; tr -d '\r' < $R/out | grep -o "Username for '[^']*'" | head -1
if [ $rc -eq 124 ] && grep -q "Username for" $R/out; then
  echo "BUG: skt ticket closeout plan waited on git's terminal credential prompt until killed"; exit 1; fi
exit 0
