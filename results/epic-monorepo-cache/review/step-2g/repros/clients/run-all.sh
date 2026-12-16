#!/usr/bin/env bash
# Runs every R2G-C repro, then its CONTROL=1 twin. Expect "exit=1 control=0" while a bug is present; 0/0 when fixed.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients; cd $S; mkdir -p out
for f in repros/R2G-C*.sh; do
  n=$(basename $f .sh); timeout 600 bash $f > out/$n.txt 2>&1; a=$?
  CONTROL=1 timeout 600 bash $f > out/$n.ctl.txt 2>&1; echo "$n exit=$a control=$?"; done
