#!/usr/bin/env bash
# R2E-C5 (silent misreport, human block): a warning case on an `announced` answer (the real engine adds
# WTA-PRUNE-SIBLING-KEPT there, plan.py _warn_siblings) is not printed: skt passthrough prints cases only when
# outcome == "ok" (wta.py:616) and Java WtaCommand only when r.ok(). It is in the stdout JSON only.
# Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C5; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py
export ANN_PATCH='res["delete"]["worktrees"]=["/w"]; cases=[{"id":"WTA-PRUNE-SIBLING-KEPT","class":"warning","subject":"/other","detail":"a missing registration this verb leaves in place"}]'
out=$(SKT wta close-out --home /x 2>&1 >/dev/null); echo "$out"
. $S/lib/jenv.sh
j=$(jbang $S/lib/jprobe2/JAnn.java $S/docs/warn-case.json close-out --home /x 2>/dev/null)
bad=0
case "$out" in *PRUNE-SIBLING-KEPT*) ;; *) echo "BUG: skt did not print the announced answer's warning case"; bad=1;; esac
case "$j" in *PRUNE-SIBLING-KEPT*) ;; *) echo "BUG: java (WtaCommand lines) did not print it"; bad=1;; esac
exit $bad
