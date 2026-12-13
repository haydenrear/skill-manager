source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r8; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/media/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git --git-dir $ST worktree lock --reason "on removable media" $R/media/wt
mkdir bk; cp -R media/wt bk/backup-copy; mv media media.unmounted     # media unmounted; an old copy lies around
wta move-detect --store $ST --search $R/bk --repair | python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],[c["id"] for c in d["cases"]],d["result"]["registrations"])'
cat $ST/worktrees/wt/gitdir
