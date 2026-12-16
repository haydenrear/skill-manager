# Test driver (not part of the engine): runs `wta` with $HOOK_CMD run once (another process)
# right before the first act step whose op is $HOOK_OP -- after the act re-planned under its locks
# and compared the digest. Nothing in the checkout is modified; the wrap is in this process only.
import os, subprocess, sys
from wta import plan, cli
_orig = plan._before_step
_done = [False]
def before(i, s):
    if not _done[0] and os.environ.get("HOOK_CMD") and s.get("op") == os.environ.get("HOOK_OP", "worktree"):
        _done[0] = True
        r = subprocess.run(["bash", "-c", os.environ["HOOK_CMD"]], capture_output=True, text=True)
        sys.stderr.write(f"[hook before step {i} ({s['op']}) exit={r.returncode}] {r.stdout[-300:]}{r.stderr[-300:]}\n")
    _orig(i, s)
plan._before_step = before
sys.exit(cli.main(sys.argv[1:]))
