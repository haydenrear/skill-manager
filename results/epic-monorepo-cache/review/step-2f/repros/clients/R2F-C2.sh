#!/usr/bin/env bash
# R2F-C2 (wrong exit after a real deletion): wta's parsers keep argparse's allow_abbrev (wta cli.py:33-55), so
# `close-out --worktree W --ye --pl D` is a confirmed act: the real engine deletes W and answers ok. Both
# clients decide "was this a confirm?" by the literal token "--yes" (skt wta.py:473-475 _confirms, used by
# protocol_problem :458-470; Java WtaClient.protocolProblem WtaClient.java:385-391 args.contains("--yes")), so they call
# the completed deletion SKM-WTA-DISAGREES, exit 21, "a wta that acts here predates announce-then-confirm",
# and advise re-pinning -- the deletion is never reported as done.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients/lib/real.sh R2F-C2
mkup; mkdir -p $R/stores
WTA add --store-root $R/stores --url $R/up --home-id A --path $R/wt1 >/dev/null
WTA add --store-root $R/stores --url $R/up --home-id B --path $R/wt2 >/dev/null
bad=0
D=$(WTA close-out --worktree $R/wt1 | plan_of)
out=$(SKT wta close-out --worktree $R/wt1 --ye --pl $D 2>&1 >/dev/null); rc=$?
echo "skt: exit $rc; wt1 still there: $([ -d $R/wt1 ] && echo yes || echo no)"; echo "$out" | head -2
[ ! -d $R/wt1 ] && [ $rc -ne 0 ] && { echo "BUG: skt: wta deleted wt1 (a confirmed act) but skt reports SKM-WTA-DISAGREES, exit $rc"; bad=1; }
D=$(WTA close-out --worktree $R/wt2 | plan_of)
j=$(jbang $S/lib/jprobe3/JRun.java $S/sm/wta/bin/wta close-out --worktree $R/wt2 --ye --pl $D 2>/dev/null | grep -v 'Picked up')
echo "java: $(echo "$j" | grep -E 'FAILURE|EXIT=')"; 
[ ! -d $R/wt2 ] && case "$j" in *DISAGREES*) echo "BUG: java: wta deleted wt2 but the client reports SKM-WTA-DISAGREES"; bad=1;; esac
exit $bad
