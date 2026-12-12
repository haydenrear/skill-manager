#!/usr/bin/env python3
"""Build-and-test cost of tla-spec-dev in a fresh worktree home, WITHOUT moon.

GOAL-moon-cache-savings baseline (epic monorepo-cache, MRC-29 #518; rerun by
MRC-40 #529 on the integrated tip).

What it does, per home (``cold``, then ``warm``):

1. ``skill-manager home clone --from <source home> --to <scratch>/<home>``,
   with the checkout's raw build (``./skill-manager``), never a pinned shim.
   Recorded, but NOT part of the build/test reading.
2. The build/test steps below, run in the CLONED home's copy of the plugin
   (``<home>/plugins/tla-spec-dev``), each timed (wall clock) and bracketed by
   ``sync; df -kP`` on the volume holding the scratch area. The reading is the
   free-space delta, never ``du``.

``cold`` is the first home, with every tool cache empty. ``warm`` is a second,
equally fresh home: the measurement's own tool caches (uv, pip, gradle, jbang,
maven) are now filled by ``cold``, exactly as a user's ``~/.cache/uv`` or
``~/.gradle`` would be; nothing at the HOME level is shared, because today
nothing is (no moon, no shared output store). The cold/warm difference is
therefore what tool caches already buy; whatever moon adds must come out of
the warm figure.

Isolation: every cache and agent home variable points under the scratch root,
so the run writes nothing to the operator's ``~/.cache``, ``~/.gradle``,
``~/.jbang``, ``~/.m2``, ``~/.claude``, ``~/.codex`` or ``~/.skill-manager``.

Volume: ``--volume dedicated`` (default on macOS) makes a fixed-size APFS
image for the run, so other processes cannot move the free-space reading;
``--volume host`` measures on the volume holding ``--scratch`` and records the
idle noise beside every reading.

Usage (from a skill-manager checkout root):

    python3 results/epic-monorepo-cache/baseline/moon/measure_tla_spec_dev.py \
        --source-home "$PWD/.skill-manager" --out <dir>

Writes ``<out>/reading.json`` and per-step logs under ``<out>/logs/``.
"""
from __future__ import annotations

import argparse
import json
import os
import platform
import shutil
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

SCHEMA = "tla-spec-dev-build-cost/v1"
PLUGIN = "tla-spec-dev"

# (name, cwd relative to the plugin root, argv). The plugin README's own
# recipes; a step's exit code is recorded, a red test does not stop the run.
STEPS = [
    ("skt-pytest", "skills/skt",
     ["uv", "run", "--group", "dev", "pytest", "-q", "-p", "no:cacheprovider"]),
    ("plugin-pytest", ".",
     ["uv", "run", "--with", "pytest", "--with", "pyyaml", "-m", "pytest", "tests", "-q",
      "-p", "no:cacheprovider"]),
    ("git-epic-workflow-pytest", ".",
     ["uv", "run", "--with", "pytest", "--with", "pyyaml", "-m", "pytest",
      "skills/git-epic-workflow/scripts/tests", "-q", "-p", "no:cacheprovider"]),
    ("test-graph-scripts-pytest", ".",
     ["uv", "run", "--with", "pytest", "--with", "pyyaml", "-m", "pytest",
      "skills/test-graph/scripts/tests", "-q", "-p", "no:cacheprovider"]),
    ("graph-describe", ".",
     ["python3", "skills/test-graph/scripts/discover.py", "--test-graph-root", "test_graph",
      "sktHooks"]),
]


def now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def free_kib(path: Path) -> int:
    subprocess.run(["sync"], check=False)
    out = subprocess.run(["df", "-kP", str(path)], capture_output=True, text=True,
                         check=True).stdout.strip().splitlines()[-1].split()
    return int(out[3])


def idle(path: Path, samples: int = 5, gap: float = 1.0) -> dict:
    values = []
    for i in range(samples):
        values.append(free_kib(path))
        if i < samples - 1:
            time.sleep(gap)
    return {"samples": samples, "gap_s": gap, "spread_kib": max(values) - min(values),
            "drift_kib": values[0] - values[-1]}


def run(argv, cwd: Path, env: dict, log: Path, timeout: int) -> tuple[int, int]:
    log.parent.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    with log.open("w") as fh:
        fh.write(f"$ (cd {cwd} && {' '.join(argv)})\n")
        fh.flush()
        try:
            exit_code = subprocess.run(argv, cwd=cwd, env=env, stdout=fh,
                                       stderr=subprocess.STDOUT, timeout=timeout).returncode
        except subprocess.TimeoutExpired:
            exit_code = 124
            fh.write(f"\n[measure] timed out after {timeout}s\n")
        except FileNotFoundError as missing:
            exit_code = 127
            fh.write(f"\n[measure] {missing}\n")
    return exit_code, int((time.monotonic() - started) * 1000)


def tail(log: Path, n: int = 3) -> list[str]:
    try:
        return [l for l in log.read_text(errors="replace").splitlines() if l.strip()][-n:]
    except OSError:
        return []


def make_env(scratch: Path, home: Path, workspace: Path) -> dict:
    tools = scratch / "tool-caches"
    env = {k: v for k, v in os.environ.items()
           if k not in {"SKILL_MANAGER_HOME", "VIRTUAL_ENV", "PYTHONPATH"}}
    env.update({
        "SKILL_MANAGER_HOME": str(home),
        "CLAUDE_HOME": str(workspace),
        "CODEX_HOME": str(workspace / ".codex"),
        "GEMINI_HOME": str(workspace / ".gemini"),
        "SKILL_MANAGER_SHARED_STORE": str(tools / "sm-shared-store"),
        "UV_CACHE_DIR": str(tools / "uv"),
        "UV_PYTHON_INSTALL_DIR": str(tools / "uv-python"),
        "UV_TOOL_DIR": str(tools / "uv-tools"),
        "PIP_CACHE_DIR": str(tools / "pip"),
        "npm_config_cache": str(tools / "npm"),
        "GRADLE_USER_HOME": str(tools / "gradle"),
        "GRADLE_OPTS": "-Dorg.gradle.daemon=false",
        "JBANG_DIR": str(tools / "jbang"),
        "JBANG_REPO": str(tools / "m2"),
        "JAVA_TOOL_OPTIONS": "-Djava.net.preferIPv6Addresses=true",
        "XDG_CACHE_HOME": str(tools / "xdg"),
    })
    return env


def measure_home(label: str, args, scratch: Path, out: Path) -> dict:
    workspace = scratch / f"home-{label}"
    home = workspace / ".skill-manager"
    for sub in (".claude", ".codex", ".gemini"):
        (workspace / sub).mkdir(parents=True, exist_ok=True)
    env = make_env(scratch, home, workspace)
    logs = out / "logs" / label
    record = {"label": label, "home": str(home), "idle_before": idle(scratch)}

    before = free_kib(scratch)
    code, ms = run([str(args.cli), "home", "clone", "--from", str(args.source_home),
                    "--to", str(home)], args.checkout, env, logs / "home-clone.log",
                   args.timeout)
    after = free_kib(scratch)
    record["clone"] = {"exit": code, "wall_ms": ms, "df_delta_kib": before - after,
                       "tail": tail(logs / "home-clone.log")}
    plugin = home / "plugins" / PLUGIN
    record["plugin_present"] = plugin.is_dir()
    if not plugin.is_dir():
        record["steps"] = []
        return record

    record["idle_before_steps"] = idle(scratch)
    steps = []
    start_free = free_kib(scratch)
    free = start_free
    total_ms = 0
    for name, rel, argv in STEPS:
        if args.only and name not in args.only:
            continue
        code, ms = run(argv, plugin / rel, env, logs / f"{name}.log", args.timeout)
        now_free = free_kib(scratch)
        steps.append({"name": name, "cwd": rel, "argv": argv, "exit": code, "wall_ms": ms,
                      "df_delta_kib": free - now_free, "tail": tail(logs / f"{name}.log")})
        free = now_free
        total_ms += ms
    record["steps"] = steps
    record["build_test"] = {"wall_ms": total_ms, "df_delta_kib": start_free - free,
                            "every_step_exited_zero": all(s["exit"] == 0 for s in steps)}
    return record


def attach_volume(base: Path, size: str) -> Path:
    if not shutil.which("hdiutil"):
        raise SystemExit("--volume dedicated needs hdiutil (macOS); use --volume host")
    base.mkdir(parents=True, exist_ok=True)
    image, mnt = base / "volume.dmg", base / "mnt"
    mnt.mkdir(exist_ok=True)
    if image.exists():
        image.unlink()
    subprocess.run(["hdiutil", "create", "-size", size, "-fs", "APFS", "-type", "UDIF",
                    "-volname", "tla-spec-dev-cost", "-quiet", str(image)], check=True)
    subprocess.run(["hdiutil", "attach", str(image), "-mountpoint", str(mnt), "-nobrowse",
                    "-owners", "on", "-quiet"], check=True)
    return mnt


def detach_volume(base: Path) -> None:
    mnt = base / "mnt"
    if subprocess.run(["hdiutil", "detach", str(mnt), "-quiet"]).returncode != 0:
        subprocess.run(["hdiutil", "detach", str(mnt), "-force", "-quiet"])
    (base / "volume.dmg").unlink(missing_ok=True)
    try:
        mnt.rmdir()
    except OSError:
        pass


def main() -> int:
    here = Path(__file__).resolve()
    checkout = here.parents[4]
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--checkout", type=Path, default=checkout,
                   help="skill-manager checkout whose raw build drives the clone")
    p.add_argument("--source-home", type=Path, default=checkout / ".skill-manager",
                   help="home the fresh homes are cloned from (must hold plugins/tla-spec-dev)")
    p.add_argument("--scratch", type=Path, default=checkout / "build" / "tla-spec-dev-cost",
                   help="where the volume (or, with --volume host, the homes) live")
    p.add_argument("--volume", choices=["dedicated", "host"],
                   default="dedicated" if sys.platform == "darwin" else "host")
    p.add_argument("--volume-size", default="12g")
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--timeout", type=int, default=3600, help="per step, seconds")
    p.add_argument("--only", nargs="*", help="run only these step names")
    p.add_argument("--keep", action="store_true", help="leave the homes and the volume")
    args = p.parse_args()
    args.checkout = args.checkout.resolve()
    args.source_home = args.source_home.resolve()
    args.cli = args.checkout / "skill-manager"
    args.out = args.out.resolve()
    args.out.mkdir(parents=True, exist_ok=True)
    if not (args.source_home / "plugins" / PLUGIN).is_dir():
        raise SystemExit(f"{args.source_home} holds no plugins/{PLUGIN}")

    base = args.scratch.resolve()
    if args.volume == "dedicated":
        scratch = attach_volume(base, args.volume_size).resolve() / "run"
    else:
        scratch = base / "run"
        if scratch.exists():
            subprocess.run(["chmod", "-R", "u+w", str(scratch)], check=False)
            shutil.rmtree(scratch)
    scratch.mkdir(parents=True)

    def git(*a):
        return subprocess.run(["git", "-C", str(args.checkout), *a], capture_output=True,
                              text=True).stdout.strip()

    plugin_src = args.source_home / "plugins" / PLUGIN
    reading = {
        "schema": SCHEMA,
        "started_at": now(),
        "commit": git("rev-parse", "HEAD"),
        "dirty": bool(git("status", "--porcelain")),
        "plugin_commit": subprocess.run(["git", "-C", str(plugin_src), "rev-parse", "HEAD"],
                                        capture_output=True, text=True).stdout.strip() or None,
        "platform": {"os": platform.system(), "release": platform.release(),
                     "arch": platform.machine()},
        "volume": {"kind": args.volume, "size": args.volume_size if args.volume == "dedicated"
                   else None},
        "load_average_1m_start": os.getloadavg()[0],
        "moon": False,
        "method": {
            "disk": "sync; df -kP on the scratch volume before and after each step; free-space "
                    "delta in KiB (positive = consumed); never du",
            "wall_time": "time.monotonic around each subprocess",
            "cold": "first fresh home cloned from the source home; every tool cache empty",
            "warm": "second fresh home cloned the same way; tool caches (uv, pip, gradle, "
                    "jbang, maven) filled by cold; nothing shared at the home level",
            "steps": [{"name": n, "cwd": c, "argv": a} for n, c, a in STEPS],
        },
        "homes": {},
    }
    try:
        for label in ("cold", "warm"):
            reading["homes"][label] = measure_home(label, args, scratch, args.out)
            reading["homes"][label]["load_average_1m_after"] = os.getloadavg()[0]
    finally:
        reading["finished_at"] = now()
        cold = reading["homes"].get("cold", {}).get("build_test", {})
        warm = reading["homes"].get("warm", {}).get("build_test", {})
        reading["summary"] = {
            "cold_wall_ms": cold.get("wall_ms"), "cold_df_delta_kib": cold.get("df_delta_kib"),
            "warm_wall_ms": warm.get("wall_ms"), "warm_df_delta_kib": warm.get("df_delta_kib"),
        }
        (args.out / "reading.json").write_text(json.dumps(reading, indent=2) + "\n")
        if not args.keep:
            if args.volume == "dedicated":
                detach_volume(base)
            else:
                subprocess.run(["chmod", "-R", "u+w", str(scratch)], check=False)
                shutil.rmtree(scratch, ignore_errors=True)
    print(json.dumps(reading["summary"], indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
