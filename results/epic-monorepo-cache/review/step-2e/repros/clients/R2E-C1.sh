#!/usr/bin/env bash
# R2E-C1 (bad confirm command): an announce run with --check (wta: "announce only, the default without --yes")
# prints a confirm command that keeps --check: `... --check --yes --plan D`, which the real engine refuses
# (WTA-USAGE-INVALID, exit 20, "--check announces; --yes --plan acts: give one"). skt confirm_command
# (wta.py:668) and Java WtaCaseRendering.confirmCommand drop only --yes/--plan. Exits non-zero when the bug shows.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/fx.sh R2E-C1; WT="$R/wt one ü"; mkproj "$WT"
c=$(SKT close-out --worktree "$WT" --check 2>&1 >/dev/null | confirm_of); echo "skt printed: $c"
(cd $R && eval "$c" >/dev/null 2>&1); rc=$?; echo "running it: exit $rc"
. $S/lib/jenv.sh
j=$(jbang $S/lib/jprobe2/JAnn.java confirm skill-manager wta close-out --worktree "$WT" --check 2>/dev/null); echo "java prints: $j"
bad=0; [ $rc -eq 0 ] && [ ! -d "$WT" ] || { echo "BUG: skt's confirm command does not work (exit $rc)"; bad=1; }
case "$j" in *--check*--yes*) echo "BUG: java's confirm command carries --check with --yes"; bad=1;; esac
exit $bad
