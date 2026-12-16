#!/usr/bin/env bash
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2f-clients; cd $S
for f in repros/old/R2E-C*.sh repros/R2F-C*.sh repros/DEF-*.sh; do
  n=$(basename $f .sh); timeout 600 bash $f > out/$n.txt 2>&1; echo "$n exit=$?" ; done
