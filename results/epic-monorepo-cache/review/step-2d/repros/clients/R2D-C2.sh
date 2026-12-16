#!/usr/bin/env bash
# R2D-C2: skt status's advisory path (wta.py _Probe.advisory/classify) demotes WTA-CACHE-NOT-JUDGED by id
# alone, before looking at the outcome: a close-out --check that answers `error`/21 or `refused`/20 whose
# only case is CACHE-NOT-JUDGED prints "none at risk" + an advisory line. And a case whose document class
# contradicts the catalog (ok doc, PUBLISH-STRAY-PATHS said to be `error`) is dropped by the harmless filter
# -- Java's decode is DISAGREES for every one. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
. $S/lib/env.sh $S/run/R2D-C2; export SKT_WTA=$S/lib/fakewta
bad=0
for spec in 'error:21:WTA-CACHE-NOT-JUDGED:warning' 'refused:20:WTA-CACHE-NOT-JUDGED:refusal' 'ok:0:WTA-PUBLISH-STRAY-PATHS:error'; do
  IFS=: read o x id cl <<<"$spec"
  out=$(FAKE_WTA_PY="import json; print(json.dumps({'wta':1,'verb':argv[0],'outcome':'$o','exit_code':$x,'cases':[{'id':'$id','class':'$cl'}],'result':{}})); rc=$x" \
        SKT status 2>&1 | sed -n '/^worktrees/,/^plugins/p' | grep -v '^plugins')
  echo "$o/$x $id($cl) -> $(echo $out)"
  case "$out" in *"none at risk"*) bad=1; echo "  BUG: reported none at risk";; esac
done
exit $bad
