#!/usr/bin/env bash
# R2E-C2 (silent misreport): an announced answer whose result.delete carries an item kind the client does not
# know (here "homes") is rendered "(nothing: the set is empty)", exit 0, with a confirm command that would
# delete it. Both readers (skt announcement_of wta.py:579-656; Java WtaAnnouncement.read) read only the five
# known keys and ignore the rest. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C2; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py
export ANN_PATCH='res["delete"]["homes"]=["/very/important/home"]'
out=$(SKT wta close-out --home /x 2>&1 >/dev/null); rc=$?; echo "$out"; echo "skt exit $rc"
. $S/lib/jenv.sh
j=$(jbang $S/lib/jprobe2/JAnn.java $S/docs/extra-kind.json close-out --home /x 2>/dev/null); echo "$j"
bad=0
case "$out" in *important/home*) ;; *) [ $rc -eq 0 ] && { echo "BUG: skt hid a deletion item, exit 0"; bad=1; };; esac
case "$j" in *important/home*) ;; *EXIT=0*) echo "BUG: java hid a deletion item, exit 0"; bad=1;; esac
exit $bad
