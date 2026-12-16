# Test driver (not part of the engine): runs `wta` with a step hook. After _Act.rewalk(p)
# returns -- i.e. in the window between the re-walk and the rename aside -- it runs $HOOK_CMD once
# (another process). Nothing in the checkout is modified; the wrap is in this process only.
import os, subprocess, sys
from wta import plan, cli
_orig = plan._Act.rewalk
_done = [False]
def rewalk(self, p):
    _orig(self, p)
    cmd = os.environ.get("HOOK_CMD")
    if cmd and not _done[0] and (not os.environ.get("HOOK_ON") or os.environ["HOOK_ON"] in str(p)):
        _done[0] = True
        r = subprocess.run(["bash", "-c", cmd], capture_output=True, text=True)
        sys.stderr.write(f"[hook after rewalk({p}) exit={r.returncode}] {r.stdout[-300:]}{r.stderr[-300:]}\n")
plan._Act.rewalk = rewalk
sys.exit(cli.main(sys.argv[1:]))
