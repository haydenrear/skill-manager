#!/bin/bash
# G2 + "another home's user switching branches / editing at any moment". _in_use (plan.py:143-145)
# treats a branch as in use only when a registration's HEAD names it. A worktree in the middle of
# a rebase (or bisect) has a detached HEAD while git itself holds the branch as checked out
# there (`git branch -D` refuses it). Home B's worktree is rebasing home/A/side; release of A
# announces home/A/side for deletion (not "kept: in use") and the act deletes it under B's rebase,
# whose `rebase --continue` then cannot write the branch back. Exit 1 = deleted under B.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e3; mkworld $W
ST=$W/stores/s.git
for h in A B; do wta add --store $ST --url $W/remote.git --home-id $h --path $W/homes/$h/repo --home $W/homes/$h >/dev/null; done
BW=$W/homes/B/repo
# home A has a side branch; home B's agent rebases it (a conflict stops the rebase midway)
git --git-dir=$ST update-ref refs/heads/home/A/side refs/heads/home/A/main
git -C $W/homes/A/repo switch -q home/A/side && echo side > $W/homes/A/repo/a && git -C $W/homes/A/repo commit -qam side \
  && git -C $W/homes/A/repo switch -q home/A/main
echo mine > $BW/a && git -C $BW commit -qam mine
git -C $BW rebase home/B/main home/A/side >/dev/null 2>&1   # conflict: stops with HEAD detached
echo "B's rebase state: $(ls -d $ST/worktrees/repo1/rebase-merge 2>/dev/null || ls -d $ST/worktrees/*/rebase-merge)"
echo "git's own view: $(git -C $W/homes/A/repo branch -D home/A/side 2>&1 | head -1)"
D=$(wta release --store $ST --home-id A | jf 'd["result"]["plan"]')
wta release --store $ST --home-id A | jf 'd["result"]["text"]' | grep -E 'branch|kept'
wta release --store $ST --home-id A --yes --plan $D | jf '(d["outcome"],[b["ref"] for b in d["result"]["deleted"]["branches"]])'
if ! git --git-dir=$ST rev-parse -q --verify refs/heads/home/A/side >/dev/null; then
  echo "BUG: home/A/side deleted while home B's worktree is rebasing it"; exit 1; fi
echo ok; exit 0
