#!/usr/bin/env bash
# R2E-C4 (silent misreport): git's information lines that are missing or not text/list (status {}, unpushed 5,
# or absent) render as "(clean)" / "(none)", and skt status says "git reports nothing uncommitted and nothing
# unpushed". skt _git_lines wta.py:659 and Java WtaAnnouncement.lines return [] for anything else.
# Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/R2E-C4; export SKT_WTA=$S/lib/fakewta FAKE_WTA_PY=$S/lib/ann.py
bad=0
a=$(ANN_PATCH='res["delete"]["worktrees"]=["/w"]; res["information"]["worktrees"]=[{"path":"/w","status":{"M":"f"},"unpushed":5}]' SKT wta close-out --home /x 2>&1 >/dev/null)
echo "$a" | grep -A2 '^  /w'; case "$a" in *"(clean)"*) echo "BUG: skt: unreadable status shown as (clean)"; bad=1;; esac
s=$(ANN_PATCH='res["delete"]["worktrees"]=["/w"]; res["information"]["worktrees"]=[{"path":"/w"}]' SKT status 2>&1 | grep -A1 '^worktrees')
echo "$s"; case "$s" in *"nothing uncommitted"*) echo "BUG: status: absent git lines reported as nothing uncommitted"; bad=1;; esac
. $S/lib/jenv.sh
j=$(jbang $S/lib/jprobe2/JAnn.java $S/docs/bad-info.json close-out --home /x 2>/dev/null)
case "$j" in *"(clean)"*) echo "BUG: java: unreadable status shown as (clean)"; bad=1;; esac
exit $bad
