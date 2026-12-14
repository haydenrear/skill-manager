#!/usr/bin/env bash
# R2E-C6 (acts-without-confirm): `skt close-out` refuses a wta whose catalog lacks WTA-PLAN-REQUIRED ("its
# close-out would delete on the first run"), but `skt wta close-out|release|remove` (passthrough, wta.py:914)
# runs that same older wta with no such guard -- while skt wta's HELP promises a destructive verb without
# --yes --plan deletes nothing. The fake older wta (step-2d's catalog) deletes $VICTIM as an old close-out
# would. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C6; export SKT_WTA=$S/lib/oldwta FAKE_WTA_PY=$S/lib/old-acts.py VICTIM=$R/victim
mkdir -p $VICTIM; SKT close-out --home $R/home >/dev/null 2>&1; echo "skt close-out: exit $? (refused)"
SKT wta close-out --home $R/home >/dev/null 2>&1; rc=$?; echo "skt wta close-out: exit $rc"
[ -d $VICTIM ] || { echo "BUG: skt wta close-out without --yes ran an older wta that deleted"; exit 1; }
