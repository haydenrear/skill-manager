# usage: . real.sh <name> -- scratch env + real engine ($S/sm/wta); WTA() runs it; mkup makes an upstream repo at $R/up
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients
. $S/lib/env.sh $S/run/$1
export SKT_WTA=$S/sm/wta
WTA() { PYTHONPATH=$SKT_WTA/src $PY -m wta "$@"; }
mkup() { (mkdir -p $R/up && cd $R/up && git init -q && echo a>a && git add a && git commit -qm a) >/dev/null 2>&1; }
plan_of() { $PY -c 'import json,sys; print(json.load(sys.stdin)["result"]["plan"])'; }
confirm_of() { grep -A1 '^To delete exactly this set, run:' | tail -1 | sed 's/^  //'; }
export PATH=$S/lib/bin:$PATH JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
