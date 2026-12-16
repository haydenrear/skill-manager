#!/usr/bin/env bash
# R2C-C2 (Java side) + R2C-C5 (Java side): WtaResult.decode accepts a document with no
# `cases` as a clean ok (while `cases: null` is DISAGREES), a non-object `result` as {},
# and a `verb` that is not the verb run. Exits non-zero when any is accepted as ok.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C2j; . $S/lib/jenv.sh; bad=0
for doc in '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0}' \
           '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0,"cases":[],"result":[1,2]}' \
           '{"wta":1,"verb":"manifest","outcome":"ok","exit_code":0,"cases":[]}'; do
  printf '%s' "$doc" > $R/d.json
  out=$(cd $S/lib/jprobe && jbang JProbe.java decode $R/d.json 0 2>/dev/null); echo "$doc -> $out"
  case "$out" in "RESULT outcome=ok ok=true"*) bad=1;; esac
done
exit $bad
