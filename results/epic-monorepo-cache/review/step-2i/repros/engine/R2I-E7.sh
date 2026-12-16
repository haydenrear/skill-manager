#!/bin/bash
# G5 (a killed act re-runs to completion): kill -9 in the middle of _rmtree of a directory already
# renamed aside (plan.py:1569-1571). rmtree can remove a nested repository's `.git` (which holds the
# submodule git dir `.git/modules/sub`) before the submodule checkout's `.git` FILE. The leftover
# `.repo.wta-deleting-*` then holds a gitlink whose git dir is gone; every re-run walks it, `git status`
# exits 128 and the verb refuses WTA-DIR-UNREADABLE (plan.py:1106-1114) -- the act cannot be finished
# by announcing again and confirming. (Same root as R2I-E6.) Nothing unannounced is lost.
# Layout: nested clone N (with submodule `sub`) inside worktree A/repo; close-out --worktree A/repo;
# confirm under hook_kill.py, which SIGKILLs right after rmtree removes the first directory named
# `.git`. CONTROL=1: N has no submodule (the same kill) -> the re-run finishes.
#   MODE=objects: no submodule; the kill lands inside N's `.git` (right after rmtree removes
#   `.git/objects`), leaving a `.git` with no refs/HEAD: load() reports unreadable refs and every
#   re-run refuses DIR-UNREADABLE. Any kill inside a nested repository's `.git` does this.
#   CONTROL=1 with MODE=objects: the kill lands right after N (`lib`) is removed whole -> finishes.
# Exit 1 = after the kill, the re-run announcement is refused and the leftover stays.
set -u; . "$(dirname "$0")/env.sh"
M=${MODE:-submodule}; W=$S/w-r2i-e7-$M${CONTROL:-}; mkworld $W; ST=$W/stores/s.git; A=$W/homes/A; N=$A/repo/vendor/lib
git init -q -b main $W/subup && echo s > $W/subup/s && git -C $W/subup add s && git -C $W/subup commit -qm S
wta add --store $ST --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
git clone -q $W/up $N
[ "${CONTROL:-}" = 1 ] || [ $M = objects ] || { git -C $N submodule add -q $W/subup sub >/dev/null 2>&1; git -C $N commit -qm sub; }
ANN=$(wta close-out --worktree $A/repo); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
KN=.git; [ $M = objects ] && { KN=objects; [ "${CONTROL:-}" = 1 ] && KN=lib; }
KILL_NAME=$KN KILL_AFTER_RMDIR=1 wta_kill close-out --worktree $A/repo --yes --plan $D >/dev/null; echo "act exit $? (137 = killed)"
LEFT=$(ls -d $A/.repo.wta-deleting-* 2>/dev/null | head -1); echo "leftover: ${LEFT:-none}"
[ -n "$LEFT" ] && ls -d $LEFT/vendor/lib/.git $LEFT/vendor/lib/sub/.git 2>&1 | sed 's/^/  /'
ANN2=$(wta close-out --worktree $A/repo); printf "%s\n" "$ANN2" | jf '(d["outcome"],[(c["id"],c.get("detail","")[:120]) for c in d["cases"]])'
D2=$(printf "%s\n" "$ANN2" | jf 'd["result"].get("plan")' 2>/dev/null)
if [ -n "$D2" ] && [ "$D2" != None ]; then wta close-out --worktree $A/repo --yes --plan $D2 | jf '(d["outcome"],[c["id"] for c in d["cases"]])'; fi
if ls -d $A/.repo.wta-deleting-* >/dev/null 2>&1; then echo "BUG: the killed act cannot be finished; the leftover stays and every re-run refuses"; exit 1; fi
echo ok; exit 0
