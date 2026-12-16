#!/usr/bin/env bash
# R2I-C7 (stale copy never detected; CodexPluginCopy.java stale():108-113 and head()): when the marketplace's
# plugin directory is a LINKED WORKTREE (its .git is a file "gitdir: <store>/worktrees/<id>"), Codex's copy keeps
# that .git file, so `git -C <copy> rev-parse HEAD` reads the SOURCE's HEAD through the shared admin dir. After the
# source moves (a checkout outside a sync), HEAD(copy) == HEAD(source): stale() says nothing, refreshMarketplace
# never re-adds, and the copy's old files show as uncommitted changes in every listing of the worktree.
# Precondition: the plugin checkout is a linked worktree (mono-repo member); measured only with the fake add.
# CONTROL=1: the source is a plain clone (.git directory): stale() reports the moved HEAD.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/lib/cx.sh R2I-C7${CONTROL:+-control}
(mkdir store && cd store && git init -q && echo 1 > f && ln -s f lnk && git add -A && git commit -qm one && echo 2 > f && git commit -qam two) >/dev/null
if [ -z "$CONTROL" ]; then git -C store worktree add -q --detach $X/src HEAD~1 >/dev/null 2>&1
else git clone -q store src && git -C src checkout -q --detach HEAD~1; fi
fakeadd $X/src $X/copy; J keep $X/src $X/copy >/dev/null
echo "before: $(J stale $X/src $X/copy)"
git -C src checkout -q --detach $(git -C store rev-parse main)
s=$(J stale $X/src $X/copy); echo "after the source moved: $s  (copy f=$(cat copy/f), source f=$(cat src/f))"
echo "git status in the copy: $(git -C copy status --short | tr '\n' ' ')"
if [ "$s" = "STALE=none" ] && [ "$(cat copy/f)" != "$(cat src/f)" ]; then
  echo "BUG: the copy is a commit behind its source, and stale() says it is current"; exit 1; fi
exit 0
