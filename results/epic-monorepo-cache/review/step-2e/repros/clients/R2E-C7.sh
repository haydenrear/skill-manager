#!/usr/bin/env bash
# R2E-C7 (wrong exit / bad confirm): an `announced` outcome is accepted for any verb, e.g. `list`: both clients
# exit 0 and print `... list --store /x --yes --plan D`, a command wta refuses (list has no --yes). skt
# result_problem wta.py:439 and Java decode check the announcement, not that the verb announces.
# Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C7; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py ANN_PATCH='res["delete"]["worktrees"]=["/w"]'
SKT wta list --store /x >/dev/null 2>&1; rc=$?; echo "skt wta list (announced): exit $rc"
. $S/lib/jenv.sh
j=$(jbang $S/lib/jprobe2/JAnn.java $S/docs/list-ann.json list --store /x 2>/dev/null); echo "$j" | tail -2
bad=0; [ $rc -eq 0 ] && { echo "BUG: skt accepted announced for list"; bad=1; }
case "$j" in *EXIT=0*) echo "BUG: java accepted announced for list"; bad=1;; esac
exit $bad
