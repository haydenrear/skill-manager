#!/usr/bin/env bash
# R2E-C3 (silent misreport): skt status prints "information: no worktree announced (nothing a close-out would
# delete)" whenever no information came back -- also when the home's close-out (run without --yes) answered
# `ok` (wta acted, or contradicts the protocol: no error line at all), and when it crashed or timed out
# (printed above "wta could not answer"). _information_block wta.py:1490; classify never requires `announced`
# from a call that passed no --yes. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C3; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py
bad=0
for patch in 'outcome="ok"; res={"verb":"close-out","plan":"p","deleted":{"worktrees":[{"path":"/gone"}]}}' 'import sys; sys.exit(3)'; do
  out=$(ANN_PATCH="$patch" SKT status 2>&1 | grep -A3 '^worktrees'); echo "[$patch]"; echo "$out"
  case "$out" in *"nothing a close-out would delete"*) echo "  BUG: said nothing would be deleted"; bad=1;; esac
done
exit $bad
