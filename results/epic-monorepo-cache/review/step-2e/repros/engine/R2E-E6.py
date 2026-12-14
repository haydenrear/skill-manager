"""Run by R2E-E6.sh in the engine's venv: kill -9 inside _remove_dir, after the rename aside."""
import os, signal, sys
from wta import plan
from wta.cli import main
plan._rmtree = lambda p: os.kill(os.getpid(), signal.SIGKILL)
sys.exit(main(sys.argv[1:]))
