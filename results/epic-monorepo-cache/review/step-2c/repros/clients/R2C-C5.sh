#!/usr/bin/env bash
# R2C-C5: neither client checks the document's `verb` against the verb it ran. A
# `manifest` answer (ok, no cases) to `close-out --check` reads as "none at risk".
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C5; export SKT_WTA=$S/lib/fakewta
export FAKE_WTA_PY='print("{\"wta\":1,\"verb\":\"manifest\",\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[],\"result\":{}}")'
out=$(SKT status 2>&1 | grep '^worktrees'); echo "$out"
case "$out" in *"none at risk"*) echo "BUG: a manifest document answered close-out and was taken as clean"; exit 1;; esac
