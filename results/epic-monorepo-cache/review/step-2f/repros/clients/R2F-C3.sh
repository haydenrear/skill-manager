#!/usr/bin/env bash
# R2F-C3 (bad confirm command): the confirm command drops only the literal "--check" (skt wta.py:168
# ANNOUNCE_ONLY_FLAGS, :764; Java WtaCaseRendering.java:148,159). wta accepts any
# unambiguous abbreviation (argparse allow_abbrev, wta cli.py:86), so an announce run with `--chec` prints
# `... --chec --yes --plan D`, which the real engine refuses (WTA-USAGE-INVALID, exit 20). R2E-C1 again, by spelling.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients/lib/real.sh R2F-C3
mkup; mkdir -p $R/stores
WTA add --store-root $R/stores --url $R/up --home-id A --path $R/wt1 >/dev/null
bad=0
c=$(SKT wta close-out --worktree $R/wt1 --chec 2>&1 >/dev/null | confirm_of); echo "skt printed: $c"
(cd $R && eval "$c" >/dev/null 2>&1); rc=$?; echo "running it: exit $rc"
[ $rc -ne 0 ] && { echo "BUG: skt's confirm command for an announce run with --chec is refused by wta (exit $rc)"; bad=1; }
j=$(jbang $S/lib/jprobe2/JAnn.java confirm skill-manager wta close-out --worktree $R/wt1 --chec 2>/dev/null); echo "java prints: $j"
case "$j" in *--chec\ --yes*) echo "BUG: java's confirm command keeps --chec beside --yes"; bad=1;; esac
exit $bad
