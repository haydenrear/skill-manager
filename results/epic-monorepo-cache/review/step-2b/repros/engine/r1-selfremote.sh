source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r1; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/home1/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C home1/wt commit -q --allow-empty -m "UNPUSHED WORK"
SHA=$(git -C home1/wt rev-parse HEAD); echo unpushed=$SHA
echo "--- control: release refuses?"; wta release --checkout $R/home1/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[c["id"] for c in d["cases"]])'
# add a second remote whose URL is the store itself (a local path the user controls)
git --git-dir $ST remote add mirror $ST
echo "--- with self-remote:"; wta release --checkout $R/home1/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],d["exit_code"],[c["id"] for c in d["cases"]],d["result"])'
ls $R/stores; git -C up cat-file -t $SHA 2>&1 | head -1
