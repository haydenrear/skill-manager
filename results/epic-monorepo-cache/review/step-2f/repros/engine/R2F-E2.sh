#!/bin/bash
# G2 + a permission error (the R2E-E5 class, which MRC-51 fixed for an unreadable HEAD or an
# unreadable rebase FILE). store._held (store.py ~306) tests each state file with os.path.lexists();
# when the rebase-merge DIRECTORY cannot be searched, lexists() answers False (lstat gets EACCES), so
# the file "does not exist", the worktree is not `unreadable`, and its rebase's branch is not held.
# Home B's worktree is rebasing home/A/side (HEAD detached); its rebase-merge dir is mode 000.
# Release of A announces home/A/side for deletion and deletes it under B's rebase.
# CONTROL=1 leaves the directory readable: the branch is kept ("in use by"). Exit 1 = deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-f2; mkworld $W
ST=$W/stores/s.git
for h in A B; do wta add --store $ST --url $W/remote.git --home-id $h --path $W/homes/$h/repo --home $W/homes/$h >/dev/null; done
BW=$W/homes/B/repo
git --git-dir=$ST update-ref refs/heads/home/A/side refs/heads/home/A/main
git -C $W/homes/A/repo switch -q home/A/side && echo side > $W/homes/A/repo/a && git -C $W/homes/A/repo commit -qam side \
  && git -C $W/homes/A/repo switch -q home/A/main
echo mine > $BW/a && git -C $BW commit -qam mine
git -C $BW rebase home/B/main home/A/side >/dev/null 2>&1   # conflict: stops with HEAD detached
RM=$(git -C $BW rev-parse --git-dir)/rebase-merge
echo "rebase-merge: $RM; head-name: $(cat $RM/head-name)"
[ "${CONTROL:-}" = 1 ] || chmod 000 $RM
ANN=$(wta release --store $ST --home-id A)
echo "$ANN" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
echo "$ANN" | jf 'd["result"]["text"]' 2>/dev/null | grep -E '^  (branch|kept)'
D=$(echo "$ANN" | jf 'd["result"]["plan"]' 2>/dev/null)
[ -n "$D" ] && wta release --store $ST --home-id A --yes --plan $D | jf '(d["outcome"],[b["ref"] for b in d["result"]["deleted"]["branches"]])'
chmod 755 $RM
if ! git --git-dir=$ST rev-parse -q --verify refs/heads/home/A/side >/dev/null; then
  echo "BUG: home/A/side deleted while home B's worktree is rebasing it (rebase-merge dir unreadable)"
  echo "B's rebase now: $(git -C $BW rebase --continue 2>&1 | tail -1)"; exit 1; fi
echo ok; exit 0
