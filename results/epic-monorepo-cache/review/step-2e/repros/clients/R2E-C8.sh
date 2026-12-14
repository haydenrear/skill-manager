#!/usr/bin/env bash
# R2E-C8 (latent, Java): WtaClient.runOrThrow (WtaClient.java:399) throws WtaCaseException on an `announced`
# answer (ok() is false); the CLI's handler then renders it as a wta failure ("! ..."), with the confirm line
# "<the same command> --yes --plan D" (not a runnable command) and, under --json, {"error":"wta_announced"}
# exit 0. No production caller today. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C8; . $S/lib/jenv.sh
out=$(jbang $S/lib/jprobe2/JThrow.java $S/lib/announcer.sh close-out --home /x 2>&1 | grep -v 'Picked up'); echo "$out"
case "$out" in *"THREW"*|*"<the same command>"*) echo "BUG: announced treated as a failure / unrunnable confirm"; exit 1;; esac
