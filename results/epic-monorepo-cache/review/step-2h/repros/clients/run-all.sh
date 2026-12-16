#!/usr/bin/env bash
# Runs every R2H-C repro and its CONTROL. A repro exits 1 while its bug is present, 0 when fixed; CONTROL=1 must exit 0.
D=$(cd "$(dirname "$0")" && pwd)
for f in "$D"/R2H-C*.sh; do
  n=$(basename "$f" .sh)
  bash "$f" > "$D/$n.out" 2>&1; a=$?
  CONTROL=1 bash "$f" > "$D/$n.control.out" 2>&1; c=$?
  printf '%-8s repro exit=%s (%s)  control exit=%s\n' "$n" "$a" "$([ $a -eq 1 ] && echo 'bug present' || echo 'fixed?')" "$c"
done
