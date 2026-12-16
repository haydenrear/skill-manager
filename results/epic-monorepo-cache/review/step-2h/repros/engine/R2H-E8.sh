#!/bin/bash
# "cannot finish" / misreport: a directory tree whose paths exceed PATH_MAX (1024 on macOS) cannot be
# announced: inventory's `(d / x).is_symlink()` / ident() raise ENAMETOOLONG outside os.walk's
# onerror (plan.py:766-789), and the verb ends `error` WTA-STEP-FAILED "internal: OSError" -- not the
# WTA-DIR-UNREADABLE refusal, and nothing can ever remove the home. No loss.
# CONTROL=1: the same tree 100 levels deep (under PATH_MAX) -> announced.
# Exit 1 = the announcement fails with an internal error.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e8${CONTROL:-}; mkworld $W; H=$W/homes/D; mkdir -p $H
DEPTH=$([ "${CONTROL:-}" = 1 ] && echo 100 || echo 200)
python3 - "$H" $DEPTH <<'PY'
import os,sys
os.chdir(sys.argv[1])
for i in range(int(sys.argv[2])):
    os.mkdir("d%05d"%i); os.chdir("d%05d"%i)
open("f","w").write("x")
PY
OUT=$(wta close-out --home $H); printf "%s\n" "$OUT" | jf '(d["outcome"],[(c["id"],c.get("detail","")[:100]) for c in d["cases"]])'
if printf "%s\n" "$OUT" | grep -q '"internal'; then echo "BUG: a deep home cannot be announced (internal error)"; exit 1; fi
echo ok; exit 0
