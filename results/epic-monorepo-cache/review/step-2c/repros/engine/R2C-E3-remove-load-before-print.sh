#!/bin/bash
# remove/release load the store (and judge from that load) BEFORE they take the fingerprint.
# A commit made between store.load and fingerprint.judged is in the print, so still() sees no
# change, but custody judged the older HEAD. The delay is injected in-process (a sleep before
# fingerprint.judged) to widen a window that is otherwise milliseconds wide.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
R=$S/e3; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C H/wt checkout -q --detach        # detached at the branch tip: held, so remove may proceed
cat > $R/inject.py <<'PY'
import sys, time
import wta.fingerprint as fp
orig = fp.judged
def slow(*a, **k):
    time.sleep(3)          # the window between store.load and the print, widened
    return orig(*a, **k)
fp.judged = slow
from wta.cli import main
sys.exit(main())
PY
( sleep 1.5; git -C $R/H/wt commit -q --allow-empty -m "DETACHED WORK made mid-remove" && git -C $R/H/wt rev-parse HEAD > $R/sha ) &
uv run -q --project $S/wta python $R/inject.py remove --checkout $R/H/wt | j
wait; Y=$(cat $R/sha); echo "commit made mid-remove: $Y"
if git --git-dir $ST for-each-ref --contains $Y --format='%(refname)' | grep -v '^refs/wta-trash' | grep -q . ; then echo held; exit 0; fi
git --git-dir $ST fsck --unreachable --no-reflogs 2>/dev/null | grep -q $Y && echo "LOST: $Y is unreachable in the store (remove reported ok); only the trashed admin dir's HEAD names it"
exit 1
