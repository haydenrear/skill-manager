source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r3; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null   # store kept (another user)
ST=$(ls -d $R/stores/*.git)
git -C H/wt commit -q --allow-empty -m "pushed"; git -C H/wt push -q $R/up HEAD:refs/heads/h1
git --git-dir $ST config remote.origin.uploadpack 'sleep 5; git-upload-pack'
# a local, unpushed commit on a detached HEAD (forces the remote query); pushed branch tip
( sleep 2; git -C $R/H/wt commit -q --allow-empty -m "committed mid-release" && echo "committed $(git -C $R/H/wt rev-parse --short HEAD) at t=2s" ) &
wta release --checkout $R/H/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],d["exit_code"],[c["id"] for c in d["cases"]],d["result"])'
wait; git --git-dir $ST for-each-ref refs/heads/home/h1; git --git-dir $ST fsck --lost-found 2>/dev/null | head -3
