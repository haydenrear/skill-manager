source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r7; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/A/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/B/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
echo "h2's checkout holds an ignored-but-wanted file? no: clean, so custody passes" 
# simulate `cd $R/A && wta release --checkout wt` killed during its act phase: the journal it writes
mkdir -p $ST/wta; printf '{"verb":"release","argv":["release","--checkout","wt"],"pid":1,"started":0}\n' > $ST/wta/journal.json
# later, from another directory, an unrelated read-mostly verb on the same store
cd $R/B && wta prune --store $ST | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[ (c["id"],c["detail"]) for c in d["cases"]])'
ls $R/A $R/B; git --git-dir $ST worktree list
