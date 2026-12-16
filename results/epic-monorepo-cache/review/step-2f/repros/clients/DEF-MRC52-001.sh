#!/usr/bin/env bash
# DEF-MRC52-001 re-check: wta <verb> --help writes argparse's usage on stdout, then its JSON document
# (wta cli.py: _Parser.exit -> _HelpShown after argparse printed help; main() then writes the JSON), so both
# clients answer SKM-WTA-NOT-JSON (21) to `<client> wta close-out --help` although their help says it prints
# wta's usage as JSON. Exits 1 while it holds.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients/lib/real.sh DEF1
echo "engine stdout, first lines:"; WTA close-out --help | head -2 | cut -c1-100
out=$(SKT wta close-out --help 2>&1 >/dev/null); rc=$?; echo "$out" | head -2; echo "skt exit $rc"
j=$(jbang $S/lib/jprobe3/JRun.java $S/sm/wta/bin/wta close-out --help 2>/dev/null | grep -E 'FAILURE|EXIT='); echo "java: $j"
[ $rc -eq 21 ] && { echo "BUG: (DEF-MRC52-001 still open) skt wta close-out --help -> SKM-WTA-NOT-JSON exit 21"; exit 1; }
