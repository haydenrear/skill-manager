#!/usr/bin/env bash
# R2C-C1: `skt wta <verb>` (the passthrough) never classifies wta's answer. Non-JSON exit 0,
# partial JSON exit 0, a "refused" document exiting 0, and a Python crash (exit 1) all come
# back unchanged -- never SKM-WTA-*/21 as worktree-engine.md's exit table and wta.py's HELP promise.
# Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C1; export SKT_WTA=$S/lib/fakewta
bad=0
check() { FAKE_WTA_PY=$2 SKT wta close-out --check --home "$R/home" >/dev/null 2>$R/err; rc=$?
  if [ $rc -ne $3 ]; then echo "BUG $1: skt wta exited $rc, expected $3 ($(tail -1 $R/err))"; bad=1; else echo "ok  $1: $rc"; fi; }
check not-json      'print("hello, not json")' 21
check partial-json  'print("{\"wta\":1,\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[")' 21
check refused-exit0 'print("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"refused\",\"exit_code\":20,\"cases\":[{\"id\":\"WTA-WORK-STASH\",\"class\":\"refusal\"}]}")' 21
check crash         'raise RuntimeError("boom")' 21
exit $bad
