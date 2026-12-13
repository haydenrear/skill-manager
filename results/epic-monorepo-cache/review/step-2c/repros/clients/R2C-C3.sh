#!/usr/bin/env bash
# R2C-C3: one non-UTF-8 byte on wta's STDERR (git echoing a Latin-1 path, say) makes
# skt status drop a valid refused document -- the engine's WTA-WORK-STASH is never shown --
# and report an untyped "UnicodeDecodeError" with no SKM-WTA id and no remedy
# (run_json: Popen(text=True) decodes both pipes strictly; status.py's catch-all).
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C3; export SKT_WTA=$S/lib/fakewta
export FAKE_WTA_PY='sys.stderr.buffer.write(b"warning: \xe9t\xe9\n"); print("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"refused\",\"exit_code\":20,\"cases\":[{\"id\":\"WTA-WORK-STASH\",\"class\":\"refusal\",\"subject\":\"stash@{0}\"}]}"); rc=20'
out=$(SKT status 2>&1 | sed -n '/^worktrees/,/^plugins/p'); echo "$out"
echo "$out" | grep -q 'WTA-WORK-STASH' || { echo "BUG: the engine's WTA-WORK-STASH was dropped"; exit 1; }
