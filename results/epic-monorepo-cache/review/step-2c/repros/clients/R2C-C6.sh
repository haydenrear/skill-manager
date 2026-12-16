#!/usr/bin/env bash
# R2C-C6 (doc/remedy): skt prints the catalog's client-case remedy, which is written for the
# Java client: SKM-WTA-UNAVAILABLE tells the agent to "set SKILL_MANAGER_WTA", a variable skt
# never reads (skt's override is SKT_WTA). Same for SKM-WTA-NOT-JSON. Exits non-zero when shown.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2c-clients
. $S/lib/env.sh $S/run/R2C-C6
mkdir -p $R/fw && cp -R $S/lib/fakewta/. $R/fw/ && sed -i '' 's/^dependencies = \[\]/dependencies = ["requests"]/' $R/fw/pyproject.toml
[ -x $P/skills/skt/.venv/bin/skt ] || (cd $P && uv sync --quiet --project skills/skt)
out=$(cd $R && SKT_WTA=$R/fw PATH=/usr/bin:/bin $P/skills/skt/.venv/bin/skt status 2>&1 | sed -n '/^worktrees/,/^plugins/p'); echo "$out"
echo "$out" | grep -q 'SKM-WTA-UNAVAILABLE' && echo "$out" | grep -q 'SKILL_MANAGER_WTA' && ! echo "$out" | grep -q 'SKT_WTA' \
  && { echo "BUG: skt's remedy names SKILL_MANAGER_WTA, which skt ignores"; exit 1; }
exit 0
