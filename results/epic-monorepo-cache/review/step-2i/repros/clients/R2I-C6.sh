#!/usr/bin/env bash
# R2I-C6 (writes outside the copy; CodexPluginCopy.java keepSymlinks():91-100): `Files.exists(at, NOFOLLOW_LINKS)`
# and `createSymbolicLink(at, ..)` guard only the last component. When the copy already holds a path component
# as a symlink to a directory (a source where `d` was a link, kept by an earlier keepSymlinks, later turned into a
# real directory holding a link `d/l`), keepSymlinks creates `l` inside the symlink's target, outside the copy.
# Precondition: Codex re-copies over the old version dir without deleting it first (not measured).
# CONTROL=1: the copy holds `d` as a real directory: the link lands inside the copy.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/lib/cx.sh R2I-C6${CONTROL:+-control}
mkdir -p src/d outside copy && (cd src && git init -q && echo r > real && ln -s ../real d/l && git add -A && git commit -qm s) >/dev/null
if [ -z "$CONTROL" ]; then ln -s $X/outside copy/d; else mkdir copy/d; fi
J keep $X/src $X/copy
ls -la outside | grep -- '->' | sed "s#$X#\$X#g"
if [ -L $X/outside/l ]; then echo "BUG: keepSymlinks wrote $X/outside/l, outside the copy $X/copy"; exit 1; fi
exit 0
