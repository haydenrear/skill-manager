# Test driver (not part of the engine): runs `wta`, and SIGKILLs this process (a real kill -9) right
# after rmtree removes the $KILL_AFTER_RMDIR-th directory whose name is $KILL_NAME (default ".git")
# -- i.e. in the middle of _rmtree of a directory already renamed aside. Nothing in the checkout is
# modified; the wrap is in this process only.
import os, signal, sys
from wta import cli
_rmdir = os.rmdir
_n = [0]
def rmdir(path, *a, **kw):
    _rmdir(path, *a, **kw)
    if os.path.basename(str(path)) == os.environ.get("KILL_NAME", ".git"):
        _n[0] += 1
        if str(_n[0]) == os.environ.get("KILL_AFTER_RMDIR", "1"):
            sys.stdout.flush(); os.kill(os.getpid(), signal.SIGKILL)
os.rmdir = rmdir
sys.exit(cli.main(sys.argv[1:]))
