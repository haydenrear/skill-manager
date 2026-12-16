source /private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine/env.sh
R=$S/r5; rm -rf $R; mkdir -p $R; cd $R
printf '#!/bin/sh\nsleep 6; echo "ssh: unreachable" >&2; exit 255\n' > slowssh; chmod +x slowssh
URL=ssh://fakehost.invalid/team/repo.git
# the operator's existing clone, with work that exists nowhere else
git init -q -b main clone && git -C clone commit -q --allow-empty -m "ONLY COPY OF THIS WORK" && git -C clone remote add origin $URL
W=$(git -C clone rev-parse HEAD); echo work=$W
# P1: wta add creates the store at P, its fetch is slow and then fails -> rollback rmtree(P)
( GIT_SSH=$R/slowssh wta add --store $R/P.git --url $URL --home-id h1 --path $R/H1/wt | python3 -c 'import json,sys;d=json.load(sys.stdin);print("P1 add:",d["outcome"],[c["id"] for c in d["cases"]])' ) &
sleep 2
# P2: adopt the clone into the same store while P1's fetch is in flight (P1 holds no lock yet)
wta adopt $R/clone --store $R/P.git --home-id h2 | python3 -c 'import json,sys;d=json.load(sys.stdin);print("P2 adopt:",d["outcome"],[c["id"] for c in d["cases"]],d["result"].get("kept_gitdir"))'
cat clone/.git; wait
echo "--- after:"; ls -d P.git 2>&1; git -C clone log --oneline -1 2>&1 | head -1
find $R -type d -name objects | head; git -C clone fsck 2>&1 | head -2
