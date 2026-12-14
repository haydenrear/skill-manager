#!/usr/bin/env bash
# R2D-C6: status accepts a `list` answer whose result lacks `worktrees` (real list always carries at least
# the main checkout): _read_list's _items_of(None) is [], so no project worktree is examined and status says
# "none at risk". The real engine on the same project names WTA-WORK-DETACHED-COMMITS. A result of the wrong
# shape for its verb is not "complete". Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
. $S/lib/env.sh $S/run/R2D-C6
(cd $R && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q --detach $R/wt1 && cd $R/wt1 && echo x>x && git add x && git commit -qm only-here)
real=$(SKT_WTA=$S/sm/wta SKT status 2>&1 | grep -A1 '^worktrees'); echo "real engine: $real"
export SKT_WTA=$S/lib/fakewta
export FAKE_WTA_PY="import json; print(json.dumps({'wta':1,'verb':argv[0],'outcome':'ok','exit_code':0,'cases':[],'result':{}}))"
out=$(SKT status 2>&1 | grep '^worktrees'); echo "list result {}: $out"
case "$out" in *"none at risk"*) echo "BUG: a list result with no worktrees read as none at risk"; exit 1;; esac
exit 0
