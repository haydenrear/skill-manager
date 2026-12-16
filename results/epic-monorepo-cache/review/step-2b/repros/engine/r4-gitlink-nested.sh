source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r4; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
mkupstream lib   # a repo that will be nested at a gitlink path
git -C up -c protocol.file.allow=always submodule -q add $R/lib lib && git -C up rm -q --cached .gitmodules && rm up/.gitmodules
git -C up commit -q -m "gitlink lib, no .gitmodules"; git -C up ls-tree HEAD
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt --home $R/H >/dev/null
# populate the gitlink path with a clone at the recorded commit, then do private work on a side branch
git clone -q $R/lib H/wt/lib
git -C H/wt/lib switch -q -c private && git -C H/wt/lib commit -q --allow-empty -m "PRIVATE WORK in nested repo" && git -C H/wt/lib switch -q main
git -C H/wt/lib stash list; git -C H/wt status --porcelain --ignored --untracked-files=all; echo "(status above: empty means clean)"
P=$(git -C H/wt/lib rev-parse private)
wta close-out --home $R/H --home-id h1 | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],d["exit_code"],[c["id"] for c in d["cases"]],d["result"].get("removed"))'
ls $R/H 2>&1; git -C lib cat-file -t $P 2>&1|head -1
