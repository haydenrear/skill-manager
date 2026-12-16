#!/bin/bash
# G1 at its state (the target worktree), act window: the announcement and the re-plan under the
# locks hash the target's whole `git status --porcelain=v2` (index blob ids included, plan.py:818),
# but each act step compares only `_work_sig` = the untracked lines + `git diff <tip>` (work tree vs
# HEAD; plan.py:783-789, :1639). Content that exists only in the INDEX (staged, then the work-tree
# file changed again) is not in that signature: staged between the re-plan and the worktree step
# (another process), it is deleted by the step, never announced.
# Inside repositories are compared on the full item (status hash included) and do not have this gap.
# CONTROL=1: the hook writes a work-tree change instead (diff changes) -> the step stops.
# Exit 1 = the act removed A/repo although its index then held a version announced nowhere.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-r2i-e4${CONTROL:-}; mkworld $W
ST=$W/stores/s.git; A=$W/homes/A; R=$A/repo
wta add --store $ST --url $W/remote.git --home-id A --path $R --home $A >/dev/null
echo v2 > $R/a                                         # announced: a modified in the work tree only
ANN=$(wta close-out --worktree $R); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
if [ "${CONTROL:-}" = 1 ]; then HOOK_CMD="echo v3 > $R/a"
else HOOK_CMD="echo 'staged only' > $R/a && git -C $R add a && echo v2 > $R/a"; fi   # index != work tree
export HOOK_CMD HOOK_OP=worktree
OUT=$(wta_step_hooked close-out --worktree $R --yes --plan $D); printf "%s\n" "$OUT" | jf '(d["outcome"],[(c["id"],c.get("detail","")[:120]) for c in d["cases"]])'
if [ "${CONTROL:-}" != 1 ] && [ ! -e $R ]; then echo "BUG: A/repo removed with a staged version ('staged only') that no announcement named"; exit 1; fi
if [ "${CONTROL:-}" = 1 ] && [ ! -e $R ]; then echo "BUG(control): work-tree change not seen"; exit 1; fi
echo ok; exit 0
