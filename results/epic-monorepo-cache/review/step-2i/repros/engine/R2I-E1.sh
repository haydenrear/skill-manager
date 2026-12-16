#!/bin/bash
# G1 at its state: an INSIDE repository's commits only here are in the digest only as the first
# ONLY_HERE_MAX (100) shas plus the count (_oh_fields, plan.py:953-954; inventory :1069). Unlike the
# deleted worktrees and stores (plan.secret, :1258/:1274), inside items carry no full set, so a change
# beyond the 100th sha that keeps the count is not PLAN-CHANGED, and the act deletes a commit that was
# in no announced set. The PR body says "The digest covers the full set."
# Layout: nested clone N inside worktree A/repo; 101 local commits on main (newest); a branch x whose
# reflog holds one old-dated, reflog-only commit O1. After the announcement x's reflog swaps O1 for
# another old-dated reflog-only commit O2 (ref tips unchanged; count unchanged; top 100 unchanged).
# CONTROL=1: the same reflog swap with only 3 local commits on main (under the cap) -> PLAN-CHANGED.
# Exit 1 = the confirm deleted N although O2 was not in the announced set.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e1${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/remote.git $N; cd $N
K=101; [ "${CONTROL:-}" = 1 ] && K=3
for i in $(seq $K); do git commit -q --allow-empty -m "c$i"; done
mk_old() { GIT_COMMITTER_DATE="2001-01-0$1T00:00:00" GIT_AUTHOR_DATE="2001-01-0$1T00:00:00" \
           git commit-tree -p origin/main -m "old$1" "HEAD^{tree}"; }
O1=$(mk_old 1); O2=$(mk_old 2)
git branch x origin/main; T=$(git rev-parse x)
git update-ref refs/heads/x $O1; git update-ref refs/heads/x $T      # O1 now only in x's reflog
cd /
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
CNT=$(printf "%s\n" "$ANN" | jf '[i["only_here_count"] for v in d["result"]["inside"] for i in (v["items"] if isinstance(v,dict) else [v]) if i["kind"]=="repository"]' 2>/dev/null)
echo "announced only_here_count of N: $CNT; O1 named: $(printf "%s\n" "$ANN" | grep -c $O1); O2 named: $(printf "%s\n" "$ANN" | grep -c $O2)"
# after the announcement: swap O1 for O2 in x's reflog (tips unchanged)
git -C $N update-ref refs/heads/x $O2; git -C $N update-ref refs/heads/x $T
E=$(git -C $N reflog show --format='%H %gd' refs/heads/x | awk -v o=$O1 '$1==o{print $2; exit}'); git -C $N reflog delete "$E"
git -C $N rev-list --count main ^origin/main >/dev/null
OUT=$(wta close-out --worktree $A/repo --yes --plan $D); printf "%s\n" "$OUT" | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if [ ! -e $N ] && ! printf "%s\n" "$ANN" | grep -q $O2; then
  echo "BUG: commit $O2 (only in N, never in the announced set) was deleted; the confirm matched the digest"; exit 1; fi
echo ok; exit 0
