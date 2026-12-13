#!/usr/bin/env bash
# R2C-C7 (Java process handling): WtaClient.run's timeout covers only the wta process's exit.
# After waitFor returns it joins the stdout/stderr drains with no bound, so a child wta left
# behind holding the pipe keeps run() blocked for that child's whole life. Here: timeout 3 s,
# wta answers ok at once and exits, a backgrounded `sleep 25` holds stdout -> run() returns
# after ~25 s (with `sleep infinity` it never returns; no SKM-WTA-TIMEOUT).
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C7; . $S/lib/jenv.sh; mkdir -p $R/bin
printf '#!/bin/bash\nsleep 25 &\necho %q\n' '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0,"cases":[]}' > $R/bin/holder; chmod +x $R/bin/holder
out=$(cd $S/lib/jprobe && jbang JProbe.java run 3 $R/bin/holder close-out --check 2>/dev/null); echo "$out"
pkill -f '^sleep 25$' || true
secs=$(echo "$out" | sed -n 's/^ELAPSED \([0-9]*\).*/\1/p')
[ "${secs:-0}" -gt 10 ] && { echo "BUG: run() with a 3 s timeout took ${secs}s"; exit 1; }
exit 0
