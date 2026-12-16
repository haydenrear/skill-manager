#!/usr/bin/env bash
# R2F-C5 (silent misreport, strictness gap): MRC-52 made both readers require each of the five delete kinds
# and say "each a list", but a kind whose value is JSON null is still read as an empty list: skt _items_of
# (wta.py:1264-1269, used by announcement_of :675-697) and Java WtaAnnouncement.list (WtaAnnouncement.java:182-184)
# return [] for null. An announcement whose five kinds are all null renders "(nothing: the set is empty)",
# exit 0, with a confirm command -- the R2E-C2 shape (a set the client cannot show, shown as empty) by type.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients
. $S/lib/env.sh $S/run/R2F-C5; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py; . $S/lib/jenv.sh
export ANN_PATCH='res["delete"]={k: None for k in res["delete"]}'
out=$(SKT wta close-out --home /x 2>&1 >/dev/null); rc=$?; echo "$out" | grep -v WARNING; echo "skt exit $rc"
j=$(jbang $S/lib/jprobe3/JRender.java $S/docs/null-kinds.json close-out --home /x 2>/dev/null | grep -v 'Picked up\|^{'); echo "$j"
bad=0
case "$out" in *"(nothing: the set is empty)"*) [ $rc -eq 0 ] && { echo "BUG: skt: null deletion kinds shown as an empty set, exit 0"; bad=1; };; esac
case "$j" in *"(nothing: the set is empty)"*EXIT=0*) echo "BUG: java: null deletion kinds shown as an empty set, exit 0"; bad=1;; esac
exit $bad
