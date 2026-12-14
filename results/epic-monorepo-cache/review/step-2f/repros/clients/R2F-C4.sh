#!/usr/bin/env bash
# R2F-C4 (acts-without-confirm, latent; Java): the older-engine guard R2E-C6 asked for sits only in the hidden
# passthrough (WtaCommand.java:61 refuseOlderEngine). The production effect path -- SkillEffect.RunWta ->
# LiveInterpreter.java:240 -> WtaEffects.run (WtaEffects.java:89-111) -> WtaClient.run (WtaClient.java:303,372) --
# never calls WtaClient.announces(), so a destructive verb run there on an older wta (catalog without
# WTA-PLAN-REQUIRED) deletes on the first run. MRC-34 routes uninstall/remove/close-out through RunWta.
# Here an older fake wta (its close-out acts with no --yes) deletes $VICTIM through WtaEffects.run.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients
. $S/lib/env.sh $S/run/R2F-C4; . $S/lib/jenv.sh
export FAKE_WTA_PY=$S/lib/old-acts.py VICTIM=$R/victim; mkdir -p $VICTIM
out=$(jbang $S/lib/jprobe3/JEffect.java $S/lib/oldwta/bin/wta close-out --home $R/home 2>&1 | grep -v 'Picked up\|jbang\|Note:'); echo "$out"
[ -d $VICTIM ] || { echo "BUG: RunWta ran an older wta's close-out without --yes (announces()=false was never consulted) and it deleted"; exit 1; }
