import os, sys
def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    code = os.environ["FAKE_WTA_PY"]
    if os.path.isfile(code):
        code = open(code).read()
    g = {"argv": argv, "os": os, "sys": sys}
    exec(compile(code, "fake", "exec"), g)
    sys.exit(g.get("rc", 0))
