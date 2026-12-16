#!/usr/bin/env bash
# R2D-C1: `skt wta <verb>` (passthrough) checks only the document's shape (document_problem), never its
# cases against the catalog: an ok/0 document carrying WTA-OP-STEP-FAILED (catalog class error), a case id
# the catalog lacks, or a catalog refusal (WTA-WORK-STASH) exits 0. Java's WtaResult.decode rejects all
# three (DISAGREES / UNKNOWN-CASE, 21); the README says STEP-FAILED is never ok (exit 21).
# Same through every verb skt passes through. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
. $S/lib/env.sh $S/run/R2D-C1; export SKT_WTA=$S/lib/fakewta
bad=0
for verb in close-out remove release add prune; do
 for c in 'WTA-OP-STEP-FAILED:error' 'WTA-WORK-NEWTHING:warning' 'WTA-WORK-STASH:refusal'; do
  id=${c%%:*}; cl=${c##*:}
  FAKE_WTA_PY="import json; print(json.dumps({'wta':1,'verb':argv[0],'outcome':'ok','exit_code':0,'cases':[{'id':'$id','class':'$cl'}],'result':{}}))" \
    SKT wta $verb --home $R/home >/dev/null 2>&1; rc=$?
  [ $rc -eq 21 ] || [ $rc -eq 20 ] || { echo "BUG skt wta $verb: ok doc with $id ($cl) -> exit $rc"; bad=1; }
 done
done
exit $bad
