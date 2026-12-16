#!/bin/bash
# "The only refusal is an unreadable directory" / G5: an unreadable directory inside a nested
# repository's `.git` (or inside a bare store) is not seen at announce or by the re-walk, because
# inventory never descends into `.git` or a bare repository (plan.py:772-775, :789). The confirm
# renames A/repo aside, _rmtree deletes part of it and fails on the 0000 directory
# (plan.py:1128 chmods only readable directories), and the act ends STEP-FAILED with the target
# half-deleted. Every re-run announces the leftover, finds nothing unreadable, and fails the same
# way: it never completes and never says WTA-DIR-UNREADABLE.
# CONTROL=1: the 0000 directory is in the nested repository's work tree -> WTA-DIR-UNREADABLE at
# announce, nothing deleted.
# Exit 1 = the act deleted part of the target and then failed (or a re-run cannot finish), with no
# WTA-DIR-UNREADABLE refusal before anything was deleted.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e5${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $N; echo keep > $A/repo/zz-other.txt
if [ "${CONTROL:-}" = 1 ]; then X=$N/locked; mkdir -p $X/d; else X=$N/.git/objects/locked; mkdir -p $X/d; fi
echo x > $X/d/f; chmod 000 $X
trap 'chmod -R u+rwx $W 2>/dev/null' EXIT
ANN=$(wta close-out --worktree $A/repo); printf "%s\n" "$ANN" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
D=$(printf "%s\n" "$ANN" | jf 'd["result"].get("plan")')
if [ "$D" = None ]; then echo ok; exit 0; fi
R1=$(wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'); echo "act: $R1"
ls -a $A; ASIDE=$(ls -d $A/.repo.wta-deleting-* 2>/dev/null | head -1)
[ -n "$ASIDE" ] && echo "aside now holds: $(cd $ASIDE && find . -maxdepth 2 2>/dev/null | head -5 | tr '\n' ' ')"
for i in 1 2; do  # re-run to completion?
  ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"].get("plan")')
  R=$(wta close-out --worktree $A/repo --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'); echo "re-run $i: $R"
done
if ls -d $A/.repo.wta-deleting-* >/dev/null 2>&1; then
  echo "BUG: the act half-deleted A/repo and no re-run finishes; no WTA-DIR-UNREADABLE refusal came first"; exit 1; fi
echo ok; exit 0
