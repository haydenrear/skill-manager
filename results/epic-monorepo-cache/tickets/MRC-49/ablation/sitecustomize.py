"""MRC-49 mechanism ablation: WTA_MUT=<name> removes one guarantee mechanism from the engine,
in-process and in every `python -m wta` subprocess (this file is on PYTHONPATH)."""
import os
m = os.environ.get("WTA_MUT")
if m:
    import contextlib, re, shutil
    from pathlib import Path
    from wta import git, ops, plan
    if m == "G1-nocas":  # branch delete without the announced old value; store step without the ref re-check
        real = git.effect
        def eff(argv, *a, **k):
            if "update-ref" in argv and "-d" in argv:
                argv = argv[:argv.index("-d") + 2]
            return real(argv, *a, **k)
        git.effect = eff
        oh = plan._others_hold
        plan._store_changed = lambda st, planned, homes, refs: [f"{w} holds" for w in oh(st, planned, homes)]
    elif m == "G2-inuse":  # no in-use check, at plan or act time
        plan._in_use = lambda *a, **k: None
    elif m == "G3-others":  # a store is planned and deleted whatever other homes hold
        plan._others_hold = lambda *a, **k: []
    elif m == "G3-addnolock":  # add joins a store without the engine lock
        real_lock = ops.store_lock
        ops.store_lock = lambda *a, **k: contextlib.nullcontext()
    elif m == "G4-nolock":  # the act takes no store lock
        plan.store_lock = lambda *a, **k: contextlib.nullcontext()
    elif m == "G5-reverse":  # steps in reverse order: a killed act leaves what re-discovery cannot see
        real_init = plan._Act.__init__
        def init(self, p, r):
            p.steps = list(reversed(p.steps))
            real_init(self, p, r)
        plan._Act.__init__ = init
    elif m == "G6-inplace":  # a failed creation removes the store path, not only its private directory
        real_rm = shutil.rmtree
        def rm(p, *a, **k):
            p = Path(p)
            mm = re.match(r"\.(.+)\.wta-creating-", p.name)
            if mm:
                real_rm(p.parent / mm.group(1), ignore_errors=True)
            return real_rm(p, *a, **k)
        ops.shutil.rmtree = rm
