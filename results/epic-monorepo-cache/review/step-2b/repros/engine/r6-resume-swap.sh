source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r6; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C H/wt checkout -q --detach && git -C H/wt commit -q --allow-empty -m "DETACHED WORK"
D=$(git -C H/wt rev-parse HEAD); echo detached=$D
echo garbage > $ST/worktrees/wt/HEAD          # an unreadable HEAD (WTA-REF-UNREADABLE territory)
echo "--- control (remove):"; wta remove --checkout $R/H/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[c["id"] for c in d["cases"]])'
mkdir H/wt/.wta-adopting.git                    # a stray dir of that name
echo "--- adopt:"; wta adopt $R/H/wt --store $ST --home-id h1 | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[c["id"] for c in d["cases"]])'
ls $ST/worktrees 2>&1; ls -a H/wt; grep -rl $D $ST/logs $ST/worktrees 2>/dev/null || echo "no reflog holds $D any more"
