#!/usr/bin/env bash
# R2C-C4: SKT_STATUS_WTA_BUDGET=inf (or 1e400) passes status_budget()'s `> 0` check; the
# deadline is inf and Popen.communicate raises OverflowError before a healthy wta is
# read. status prints an untyped "OverflowError" (no SKM-WTA id), and a wta that names a
# risk is never heard.  Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C4; export SKT_WTA=$S/lib/fakewta
export FAKE_WTA_PY='print("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"refused\",\"exit_code\":20,\"cases\":[{\"id\":\"WTA-WORK-STASH\",\"class\":\"refusal\"}]}"); rc=20'
out=$(SKT_STATUS_WTA_BUDGET=inf SKT status 2>&1 | sed -n '/^worktrees/,/^plugins/p'); echo "$out"
echo "$out" | grep -q 'WTA-WORK-STASH' || { echo "BUG: budget=inf hid the engine's WTA-WORK-STASH"; exit 1; }
