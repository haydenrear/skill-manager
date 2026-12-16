#!/usr/bin/env bash
# R2C-C2: a document with no `cases` (or `cases: null`) is read as a clean ok:
# `skt status` prints "none at risk". worktree-engine.md says a document missing a field is
# SKM-WTA-DISAGREES. (Java: see R2C-C2-java.sh.)  Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C2; export SKT_WTA=$S/lib/fakewta
bad=0
for doc in '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0}' '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0,"cases":null}'; do
  out=$(FAKE_WTA_PY="print('$doc')" SKT status 2>&1 | grep '^worktrees')
  echo "$doc -> $out"
  case "$out" in *"none at risk"*) bad=1;; esac
done
exit $bad
