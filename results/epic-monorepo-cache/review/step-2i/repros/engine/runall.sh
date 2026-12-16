#!/bin/bash
# Runs every R2I-E repro and its control; prints the exit codes.
cd "$(dirname "$0")"
run() { local f=$1; shift; for c in "" 1; do env "$@" CONTROL=$c bash $f >../out/$f.$*.$c.log 2>&1; echo "$f $* CONTROL=${c:-0} exit=$?"; done; }
run R2I-E1.sh X=1; run R2I-E2.sh X=1; run R2I-E3.sh MODE=stale; run R2I-E3.sh MODE=noremote
run R2I-E4.sh X=1; run R2I-E5.sh X=1; run R2I-E6.sh X=1; run R2I-E7.sh MODE=submodule; run R2I-E7.sh MODE=objects
run R2I-E8.sh X=1; run R2I-E9.sh X=1; run R2I-E10.sh X=1
