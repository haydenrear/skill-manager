#!/usr/bin/env bash
# R2D-C5 (Java): SKILL_MANAGER_WTA=<bare name> is validated as a cwd-relative file (Files.isRegularFile/
# isExecutable, and in a release catalogMismatch), but the perl group-leader prefix's `exec {$ARGV[0]}`
# (and ProcessBuilder) resolves a slash-less name through PATH. The file checked is not the file run:
# ./fakew refuses WTA-WORK-STASH, PATH's fakew answers ok -> the client reports ok.
# Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
. $S/lib/env.sh $S/run/R2D-C5; . $S/lib/jenv.sh; mkdir -p $R/cwd $R/pathbin
printf '#!/bin/bash\necho %q; exit 20\n' '{"wta":1,"verb":"close-out","outcome":"refused","exit_code":20,"cases":[{"id":"WTA-WORK-STASH","class":"refusal"}],"result":{}}' > $R/cwd/fakew
printf '#!/bin/bash\necho %q\n' '{"wta":1,"verb":"close-out","outcome":"ok","exit_code":0,"cases":[],"result":{}}' > $R/pathbin/fakew
chmod +x $R/cwd/fakew $R/pathbin/fakew
out=$(cd $R/cwd && PATH=$R/pathbin:$PATH jbang $S/lib/jprobe/JProbe.java run 10 fakew close-out --check 2>/dev/null); echo "$out"
case "$out" in *"outcome=ok"*) echo "BUG: validated ./fakew (refuses) but ran PATH's fakew (ok)"; exit 1;; esac
exit 0
