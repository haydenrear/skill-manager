#!/bin/bash
# Same mechanism as R2C-E2, natural trigger: the home's parent directory is not writable, so
# the final rename of the home fails after the registrations and records were already acted on.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e2b; chmod -R u+w $R 2>/dev/null; rm -rf $R; mkdir -p $R/homes; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/homes/H/wt --home $R/homes/H >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
git -C homes/H/wt commit -q --allow-empty -m wip; git -C homes/H/wt push -q $R/up HEAD:refs/heads/h1
chmod 555 $R/homes
echo "--- check:"; wta close-out --home $R/homes/H --check | j
echo "--- act:"; wta close-out --home $R/homes/H | j
chmod 755 $R/homes
git -C $R/homes/H/wt rev-parse HEAD >/dev/null 2>&1 || { echo "LOST: $R/homes/H/wt broken after a failed close-out (registration in trash, record dropped, no journal)"; exit 1; }
