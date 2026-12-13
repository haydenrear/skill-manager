source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r2; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt --home $R/H >/dev/null
ST=$(ls -d $R/stores/*.git)
# a slow (but answering, < 30 s) remote
git --git-dir $ST config remote.origin.uploadpack 'sleep 5; git-upload-pack'
echo "--- check:"; wta close-out --home $R/H --home-id h1 --check | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[c["id"] for c in d["cases"]])'
( sleep 2; echo "operator notes written mid-close-out" > $R/H/wt/NOTES.txt; git -C $R/H/wt commit -q --allow-empty -m "committed mid-close-out"; echo "wrote NOTES.txt + commit at t=2s" ) &
wta close-out --home $R/H --home-id h1 | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],d["exit_code"],[c["id"] for c in d["cases"]],d["result"].get("removed"))'
wait; ls $R/H 2>&1; ls $R/stores
