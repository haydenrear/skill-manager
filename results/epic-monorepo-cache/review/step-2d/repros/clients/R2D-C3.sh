#!/usr/bin/env bash
# R2D-C3: `skt wta <verb>` (passthrough, wta.py:548-559) has no timeout and no process group: Popen without
# start_new_session, communicate() with no timeout. wta prints a complete answer and exits, but a process it
# started (setsid, so outside any group) holds stdout; skt waits for that process's whole life (sleep 600
# here; `sleep infinity` never returns). The SKM-WTA-TIMEOUT remedy sends the agent to exactly this command.
# Exits non-zero when skt is still waiting after 10 s.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
. $S/lib/env.sh $S/run/R2D-C3; export SKT_WTA=$S/lib/fakewta
export FAKE_WTA_PY="import subprocess, json; subprocess.Popen(['/bin/sleep','600'], start_new_session=True); print(json.dumps({'wta':1,'verb':'list','outcome':'ok','exit_code':0,'cases':[],'result':{'worktrees':[]}})); sys.stdout.flush()"
SKT wta list --store $R >/dev/null 2>&1 & pid=$!
sleep 10
if kill -0 $pid 2>/dev/null; then
  echo "BUG: skt wta list still waiting 10 s after wta answered and exited"
  pkill -f '^/bin/sleep 600$'; wait $pid; exit 1
fi
pkill -f '^/bin/sleep 600$'; exit 0
