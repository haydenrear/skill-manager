#!/usr/bin/env bash
# R2G-C1 (loss; plugin skills/skt/src/skt/closeout.py:690-709 rehearse, :1123-1180 _run_steps):
# A ticket plan whose local step writes the close's own outputs (a spec close: specs/.history/...) but has no
# commit_message is READY, and apply runs that step IN the worktree, then confirms wta's close-out of the same
# worktree. wta's digest covers names and tips, not files, so the confirm succeeds and deletes the outputs the plan
# itself just wrote -- never committed, never pushed. The commit+close block (DEF-MRC55-004) only looks at
# rehearsal["commit"]["committed"], so a plan with no commit step passes. The rehearsal's information said "(clean)".
# CONTROL=1: the same plan with close_worktree false: the output stays in the worktree.
. /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/lib/co.sh R2G-C1
D=$HOME/.skill-manager/plugins/tla-spec-dev/skills/spec-double-2/scripts; mkdir -p $D
cat > $D/tla_spec_dev.py <<'PY'
import pathlib
p = pathlib.Path("specs/.history"); p.mkdir(parents=True, exist_ok=True)
(p / "T-1-closed.md").write_text("the close record of T-1\n"); print("closed T-1")
PY
extra=; [ -n "$CONTROL" ] && extra=', "close_worktree": false'
co_new "{\"push\": false, \"spec_tickets\": [{\"id\": \"T-1\", \"summary\": \"s\"}]$extra}"
co_plan > $R/plan.txt; pc=$?; grep -E 'READY|BLOCKED|status --short|^ *\| +\(clean\)' $R/plan.txt | head -3
[ $pc -ne 0 ] && { echo "plan blocked (exit $pc): fixed"; exit 0; }
co_apply > $R/apply.txt 2>&1; ac=$?; cat $R/apply.txt | tail -4
committed=$(git -C $REPO log --all --format=%H -- specs/.history/T-1-closed.md | head -1)
if [ $ac -eq 0 ] && [ ! -e $WT ] && [ -z "$committed" ]; then
  echo "BUG: apply ran spec-close-T-1 in the worktree, then deleted the worktree: its output specs/.history/T-1-closed.md is in no commit and gone"; exit 1; fi
[ -f $WT/specs/.history/T-1-closed.md ] && echo "output kept at $WT/specs/.history/T-1-closed.md"
exit 0
