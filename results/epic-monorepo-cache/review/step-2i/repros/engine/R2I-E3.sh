#!/bin/bash
# Commits only here vs remote-tracking refs (rule question). only_here_repo (plan.py:917) puts every
# refs/remotes/* tip in the negative set without asking whether any remote still has it. A STALE
# remote-tracking ref (the branch was deleted on the remote, e.g. after a PR closed; no
# `fetch --prune` since) or one whose remote no longer exists (MODE=noremote: refs/remotes/backup/*
# with no remote "backup") makes a commit that exists nowhere else read as "no commit only here".
# It is named only as a branch tip; the only-here list (which the clients alarm on) is empty.
# Layout: nested clone N inside worktree A/repo; local branch feat with commit c, pushed to origin;
# then the remote's feat is deleted by another clone. CONTROL=1: origin still has feat.
# Exit 1 = no ref of any repository reaches c after the act and c was not in N's only_here.
set -u; . "$(dirname "$0")/env.sh"
M=${MODE:-stale}; W=$S/w-r2i-e3-$M${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/remote.git $N
git -C $N switch -q -c feat; git -C $N commit -q --allow-empty -m work; X=$(git -C $N rev-parse HEAD)
if [ $M = noremote ]; then
  [ "${CONTROL:-}" = 1 ] && git -C $N push -q origin feat
  git -C $N update-ref refs/remotes/backup/feat $X
else
  git -C $N push -q -u origin feat
  [ "${CONTROL:-}" = 1 ] || git --git-dir $W/remote.git update-ref -d refs/heads/feat   # deleted on the remote
fi
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    repository'
wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
LEFT=0; for g in $W/remote.git $ST $W/up/.git; do [ -n "$(git --git-dir $g for-each-ref --contains $X 2>/dev/null)" ] && LEFT=1; done
OH=$(printf "%s\n" "$ANN" | jf '[x for v in d["result"]["inside"] for i in (v["items"] if isinstance(v,dict) else [v]) for x in i.get("only_here") or []]')
if [ ! -e $N ] && [ $LEFT = 0 ] && ! printf "%s\n" "$OH" | grep -q $X; then
  echo "BUG: commit $X existed only in N (no remote has it) and was announced as 'no commit only here'; it is gone"; exit 1; fi
echo ok; exit 0
