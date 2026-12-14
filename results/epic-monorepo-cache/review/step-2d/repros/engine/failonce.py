# Run the wta CLI in-process with os.rename failing once for a source path matching $WTA_FAIL_SRC
# (the regression tests' _FailOnce), or os._exit(9) (a kill) when $WTA_KILL_SRC matches.
import os, sys
real = os.rename
fired = [False]
def rename(src, dst, *a, **kw):
    fs, ks = os.environ.get("WTA_FAIL_SRC"), os.environ.get("WTA_KILL_SRC")
    if ks and str(src) == ks:
        sys.stdout.flush(); os._exit(9)
    if fs and not fired[0] and str(src) == fs:
        fired[0] = True
        raise OSError(13, "Permission denied (injected)", str(src))
    return real(src, dst, *a, **kw)
os.rename = rename
import pathlib
_wt = pathlib.Path.write_text
def write_text(self, *a, **kw):
    kj = os.environ.get("WTA_KILL_JOURNAL")
    if kj and str(self) == kj:
        sys.stdout.flush(); os._exit(9)   # killed after the manifest, before this journal copy
    return _wt(self, *a, **kw)
pathlib.Path.write_text = write_text
from wta.cli import main
raise SystemExit(main(sys.argv[1:]))
