"""`hello-mono`: print the greeting the two member units document."""

import sys

from hello_mono import GREETING


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    name = argv[0] if argv else "world"
    print(f"{GREETING}, {name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
