#!/usr/bin/env bash
# R2I-C5 (the .codex copy stays dirty and is re-added every sync; skill-manager src/main/java/dev/skillmanager/agent/
# CodexPluginCopy.java copyOf():44-52 `.max(Comparator.comparing(Path::toString))`): "its newest version
# directory" is chosen by string order, so with 0.9.0 and 0.10.0 in Codex's cache it picks 0.9.0. One sync cycle
# as HarnessPluginCli.Codex runs it (stale -> `plugin add` -> keepCopyCurrent) repairs the OLD copy, leaves the
# fresh 0.10.0 copy with its symlinks deleted (git status " D", the review's "3 uncommitted"), and stale() keeps
# judging the old copy, so refreshMarketplace re-adds on every sync, forever.
# Precondition: Codex keeps the previous version's directory (not measured).
# CONTROL=1: versions 0.1.0 and 0.2.0 (string order == version order).
. /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/lib/cx.sh R2I-C5${CONTROL:+-control}
OLD=0.9.0 NEW=0.10.0; [ -n "$CONTROL" ] && { OLD=0.1.0; NEW=0.2.0; }
mkdir -p src/skills && (cd src && git init -q && echo r > real && ln -s ../real skills/link && git add -A && git commit -qm s) >/dev/null
C=$CODEX_HOME/plugins/cache/mp/p
fakeadd $X/src $C/$OLD; J keep $X/src $C/$OLD >/dev/null          # the previous version, added and repaired
(cd src && echo v2 > real && git commit -qam v2) >/dev/null      # the plugin moves on (new version)
cycle() { # one agent sync: refreshMarketplace's stale check, codex plugin add (writes $NEW), keepCopyCurrent
  local c; c=$(J copyof $CODEX_HOME mp p | sed 's/^COPY=//')
  local st; st=$(J stale $X/src $c); echo "  copyOf=$(basename $c) ${st#STALE=}" | sed "s#$X#\$X#g" | cut -c1-140
  [ "$st" = "STALE=none" ] && return 0
  fakeadd $X/src $C/$NEW; J keep $X/src "$(J copyof $CODEX_HOME mp p | sed 's/^COPY=//')" >/dev/null; return 1; }
echo "sync 1:"; cycle; echo "sync 2:"; cycle; second=$?
echo "git status in $NEW (the newest copy): $(git -C $C/$NEW status --short | tr '\n' ' ')"
if [ $second -ne 0 ] || [ -n "$(git -C $C/$NEW status --short)" ]; then
  echo "BUG: copyOf picks $OLD over $NEW: the newest copy stays dirty and sync 2 re-adds again"; exit 1; fi
exit 0
