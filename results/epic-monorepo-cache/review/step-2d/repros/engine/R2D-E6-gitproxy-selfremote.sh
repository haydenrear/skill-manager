#!/bin/bash
# R2C-E4's fix lists the transport overrides it distrusts (uploadpack, receivepack, vcs, helper URLs,
# core.sshCommand/GIT_SSH* for ssh). core.gitProxy (and GIT_PROXY_COMMAND) replaces the connection for
# git:// URLs and is not checked. A remote git://decoy.invalid/x whose proxy serves the store itself
# "confirms" every store commit; release deletes a store holding an unpushed commit, ok, exit 0.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine/repros/env.sh
R=$S/e6; rm -rf $R; mkdir -p $R; cd $R
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/home1/wt >/dev/null
ST=$(ls -d $R/stores/*.git)
git -C home1/wt commit -q --allow-empty -m "UNPUSHED WORK"; SHA=$(git -C home1/wt rev-parse HEAD)
cat > $R/proxy.sh <<P
#!/bin/bash
len=\$(dd bs=1 count=4 2>/dev/null); dd bs=1 count=\$((16#\$len - 4)) >/dev/null 2>&1   # drop the git:// request line
exec git upload-pack "$ST"
P
chmod +x $R/proxy.sh
git --git-dir $ST remote add mirror git://decoy.invalid/x
echo "--- control (git:// remote, no proxy -> unreachable):"; wta release --checkout $R/home1/wt | j
git --git-dir $ST config core.gitProxy $R/proxy.sh
echo "ls-remote via proxy: $(timeout 20 git --git-dir $ST ls-remote mirror | grep -c $SHA) line(s) advertise the unpushed commit"
echo "--- with core.gitProxy serving the store:"; wta release --checkout $R/home1/wt | j
for d in $R/up $ST; do [ -d $d ] && git --git-dir $d cat-file -e $SHA 2>/dev/null && { echo "held in $d"; exit 0; }; done
echo "LOST: release removed the store holding unpushed $SHA (now only in the trash)"
echo "--- prune --trash (the trashed store's proxy now names a path that is gone):"; wta prune --trash --root $R/stores/trash --older-than 0 | j
exit 1
