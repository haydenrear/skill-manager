#!/usr/bin/env python3
"""Is the TLA+ program model current? One reading of GOAL-model-is-current.

    python3 scripts/model_currency.py --counts           # (a)-(c), no TLC, ~1 s
    python3 scripts/model_currency.py                    # (a)-(d): every .cfg + the tests
    python3 scripts/model_currency.py --model-dir specs/desired_program_model
    python3 scripts/model_currency.py --only 'SkillManager'   # (d) for matching cfgs
    python3 scripts/model_currency.py --self-test        # can it tell a bounded pass?

The four clauses (monorepo-cache epic, #463; built by MRC-1, #464):

  (a) modules declared   every *.tla in the model directory is named by
                         spec_manifest.yaml (`model.module_files`, or a
                         `module:` of a configuration row).
  (b) removed behaviour  actions and variables that model behaviour #427
                         removed from src/ (REMOVED below). Target 0.
  (c) catalog coverage   top-level command families of the picocli tree with a
                         command path the model's catalog does not hold.
  (d) configurations     every *.cfg on disk is declared with an expectation
                         and TLC behaves as declared; <model-dir>/tests green.

Everything is DISCOVERED ON DISK and compared with what the manifest DECLARES.
A module or configuration that exists and is not declared counts against (a) or
(d): the manifest named 1 of 10 modules for two epics because nothing counted
the other nine.

Configuration rows live in the manifest under `catalog_model:` and
`slice_models:`, one mapping per .cfg:

    - {module: CliPinInternal, cfg: CliPinInternal.cfg, expectation: pass}
    - {module: X, cfg: X_regression_y.cfg, expectation: "regression-fails:SomeInvariant"}
    - {module: X, cfg: X_probe_reach.cfg, expectation: probe-4-violations}

  pass                      TLC finishes with no error.
  regression-fails[:Name]   TLC reports a violation; with a name, of that one.
  finding-fails[:Name]      same check; the healthy model against a stronger
                            reading it does not satisfy.
  probe-N-violations[:Name] run with `-continue`; exactly N distinct
                            invariants/properties are violated, Name among them.

  pass-bounded[:Name]       TLC finishes with no error over a BOUNDED state
                            space: the .cfg has a CONSTRAINT (named Name).

A `pass` under a CONSTRAINT or ACTION_CONSTRAINT in the .cfg is a pass over a
BOUNDED state space: the result carries `bounded: true` and the constraint
names, and the reading counts it as `pass_bounded`, never as a plain `pass`.
The gate is the same: a bounded pass meets only a `pass-bounded` declaration,
so `--check` fails a configuration declared `pass` that is checked under a
bound nobody declared. A `pass-bounded` configuration is a verdict on the
bounded space only, and the manifest row says which bound.

It reports; it does not gate. Exit status is 0 unless the harness itself could
not run, or `--check` is given and a clause misses its target.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

try:
    import yaml
except ModuleNotFoundError:  # the declared local signal is a bare `python3`
    if os.environ.get("MODEL_CURRENCY_REEXEC") or shutil.which("uv") is None:
        sys.exit("model_currency.py needs PyYAML: install it, or put `uv` on PATH")
    os.environ["MODEL_CURRENCY_REEXEC"] = "1"
    os.execvp("uv", ["uv", "run", "--quiet", "--with", "pyyaml", "python", __file__, *sys.argv[1:]])

# Behaviour #427 (HP-12) removed from src/ with the registry server. An action
# or variable below that a module still defines is clause (b).
REMOVED_ACTIONS = ("ServerAuthenticate", "ServerPublishTarball", "ServerSearch", "ConfigureRegistry")
REMOVED_VARIABLES = re.compile(r"^(server_\w+|cli_registry_url_configured)$")

CLI_SOURCES = ("src/main/java/dev/skillmanager/cli", "src/main/java/dev/skillmanager/commands")
ROOT_COMMAND_CLASS = "SkillManagerCli"
ROW_KEYS = ("catalog_model", "slice_models")
EXPECTATION = re.compile(
    r"^(?:(pass)|(regression-fails|finding-fails)(?::(\w+))?|probe-(\d+)-violations(?::(\w+))?"
    r"|(pass-bounded)(?::(\w+))?)$"
)


# ----------------------------------------------------------------- manifest

def tla_name(module: str) -> str:
    return module if module.endswith(".tla") else module + ".tla"


def load_manifest(model_dir: Path) -> dict:
    path = model_dir / "spec_manifest.yaml"
    if not path.is_file():
        return {}
    data = yaml.safe_load(path.read_text(encoding="utf-8"))
    return data if isinstance(data, dict) else {}


def config_rows(manifest: dict) -> tuple[dict[str, dict], list[str]]:
    """Declared configuration rows by cfg file name, and what is wrong with them."""
    rows: dict[str, dict] = {}
    problems: list[str] = []
    for key in ROW_KEYS:
        for row in manifest.get(key) or []:
            if not isinstance(row, dict) or not row.get("cfg") or not row.get("module"):
                problems.append(f"{key}: row without module and cfg: {row!r}")
                continue
            cfg = str(row["cfg"])
            if cfg in rows:
                problems.append(f"{key}: {cfg} declared twice")
                continue
            rows[cfg] = {
                "module": tla_name(str(row["module"])),
                "expectation": str(row.get("expectation", "")),
                "section": key,
            }
    return rows, problems


def declared_modules(manifest: dict, rows: dict[str, dict]) -> set[str]:
    model = manifest.get("model") or {}
    names = {tla_name(str(m)) for m in model.get("module_files") or []}
    if model.get("tla"):
        names.add(tla_name(str(model["tla"])))
    names.update(row["module"] for row in rows.values())
    return names


# ------------------------------------------------------------ (a) and (b)

def clause_a(model_dir: Path, manifest: dict, rows: dict[str, dict]) -> dict:
    on_disk = sorted(p.name for p in model_dir.glob("*.tla"))
    declared = declared_modules(manifest, rows)
    return {
        "modules_on_disk": len(on_disk),
        "modules_declared": len([m for m in on_disk if m in declared]),
        "undeclared": [m for m in on_disk if m not in declared],
        "declared_but_missing": sorted(declared - set(on_disk)),
    }


def tla_variables(text: str) -> list[str]:
    names: list[str] = []
    for block in re.finditer(r"^VARIABLES?\b(.*?)(?=^\S)", text, re.S | re.M):
        body = re.sub(r"\\\*.*", "", block.group(1))
        names += re.findall(r"\b[A-Za-z_]\w*\b", body)
    return names


def clause_b(model_dir: Path) -> dict:
    actions: list[str] = []
    variables: list[str] = []
    for path in sorted(model_dir.glob("*.tla")):
        text = path.read_text(encoding="utf-8")
        for name in REMOVED_ACTIONS:
            if re.search(rf"^{name}(\(.*?\))?\s*==", text, re.M):
                actions.append(f"{path.name}:{name}")
        variables += [f"{path.name}:{v}" for v in tla_variables(text) if REMOVED_VARIABLES.match(v)]
    return {
        "removed_actions": len(actions),
        "removed_variables": len(variables),
        "actions": actions,
        "variables": variables,
    }


# --------------------------------------------------------------------- (c)

def _balanced(text: str, start: int) -> int:
    """Index just past the parenthesis that closes the one at `start`."""
    depth = 0
    in_string = False
    i = start
    while i < len(text):
        ch = text[i]
        if in_string:
            if ch == "\\":
                i += 1
            elif ch == '"':
                in_string = False
        elif ch == '"':
            in_string = True
        elif ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    return len(text)


def picocli_commands(root: Path) -> dict[str, dict]:
    """Every `@Command`-annotated class in the CLI sources, by `Outer.Inner` name."""
    found: dict[str, dict] = {}
    for src in CLI_SOURCES:
        for path in sorted((root / src).rglob("*.java")):
            text = path.read_text(encoding="utf-8")
            for match in re.finditer(r"@(?:CommandLine\.|picocli\.CommandLine\.)?Command\(", text):
                end = _balanced(text, match.end() - 1)
                args = text[match.end():end - 1]
                cls = re.compile(r"\b(?:class|record|interface)\s+(\w+)").search(text, end)
                name = re.search(r'\bname\s*=\s*"([^"]+)"', args)
                if not cls or not name:
                    continue
                simple = cls.group(1)
                qualified = simple if simple == path.stem else f"{path.stem}.{simple}"
                # `subcommands = {A.class, B.class}` and the brace-less single form.
                subs = re.search(r"\bsubcommands\s*=\s*(\{.*?\}|[\w.]+\.class)", args, re.S)
                found[qualified] = {
                    "name": name.group(1),
                    "hidden": bool(re.search(r"\bhidden\s*=\s*true\b", args)),
                    "subcommands": re.findall(r"([\w.]+)\.class", subs.group(1)) if subs else [],
                    "file": path.stem,
                }
    return found


def _resolve(ref: str, owner_file: str, commands: dict[str, dict]) -> str | None:
    if ref in commands:
        return ref
    same_file = f"{owner_file}.{ref.rsplit('.', 1)[-1]}"
    if same_file in commands:
        return same_file
    tail = [q for q in commands if q.endswith("." + ref) or q.rsplit(".", 1)[-1] == ref.rsplit(".", 1)[-1]]
    return tail[0] if len(tail) == 1 else None


def picocli_tree(root: Path) -> tuple[dict[str, set[str]], list[str]]:
    """Visible command paths by top-level family, and subcommand refs left unresolved."""
    commands = picocli_commands(root)
    families: dict[str, set[str]] = {}
    unresolved: list[str] = []

    def walk(qualified: str, prefix: str, family: str | None) -> None:
        node = commands[qualified]
        for ref in node["subcommands"]:
            child = _resolve(ref, node["file"], commands)
            if child is None:
                unresolved.append(f"{qualified} -> {ref}")
                continue
            if commands[child]["hidden"]:
                continue
            path = f"{prefix} {commands[child]['name']}".strip()
            top = family or path
            families.setdefault(top, set()).add(path)
            walk(child, path, top)

    if ROOT_COMMAND_CLASS in commands:
        walk(ROOT_COMMAND_CLASS, "", None)
    else:
        unresolved.append(f"root command class {ROOT_COMMAND_CLASS} not found")
    return families, unresolved


def tla_string_set(text: str, name: str) -> set[str]:
    match = re.search(rf"^{name}\s*==\s*(.*?)(?:\n\n|\Z)", text, re.S | re.M)
    return set(re.findall(r'"([^"]+)"', match.group(1))) if match else set()


def clause_c(root: Path, model_dir: Path, manifest: dict) -> dict:
    catalog_module = tla_name(str((manifest.get("model") or {}).get("tla") or "SkillManager.tla"))
    path = model_dir / catalog_module
    text = path.read_text(encoding="utf-8") if path.is_file() else ""
    catalog = tla_string_set(text, "CliTopLevelCommands") | tla_string_set(text, "CliSubcommands")
    families, unresolved = picocli_tree(root)
    in_src = set().union(*families.values()) if families else set()
    uncovered = {f: sorted(paths - catalog) for f, paths in sorted(families.items()) if paths - catalog}
    return {
        "catalog_module": catalog_module,
        "families_in_src": len(families),
        "families_uncovered": len(uncovered),
        "uncovered": uncovered,
        "paths_in_src": len(in_src),
        "paths_uncovered": sum(len(v) for v in uncovered.values()),
        # The reverse direction: a catalog entry no command backs is removed
        # behaviour the catalog still models.
        "catalog_entries_without_command": sorted(catalog - in_src),
        "unresolved_subcommand_refs": unresolved,
    }


# --------------------------------------------------------------------- (d)

def infer_module(cfg: str, modules: list[str], catalog_module: str) -> str | None:
    """Module an UNDECLARED cfg belongs to, by file name, so it can still be run."""
    stem = cfg[:-4]
    for module in sorted(modules, key=len, reverse=True):
        base = module[:-4]
        if stem == base or stem.startswith(base + "_"):
            return module
    return catalog_module if stem == "MC" or stem.startswith("MC_") else None


def _continue_shim(directory: Path) -> Path | None:
    """A `tlc2` that adds `-continue`, found by run_tlc.sh's own PATH lookup.

    run_tlc.sh takes exactly two arguments, so this is the one way to give a
    probe configuration `-continue` while still running it through that script.
    """
    real = shutil.which("tlc2")
    home_tlc = Path(os.environ.get("SKILL_MANAGER_HOME", Path.home() / ".skill-manager")) / "bin/cli/tlc2"
    if real:
        body = f'exec "{real}" -continue "$@"'
    elif os.access(home_tlc, os.X_OK):
        body = f'exec "{home_tlc}" -continue "$@"'
    elif os.environ.get("TLA2TOOLS_JAR"):
        body = 'exec java -cp "$TLA2TOOLS_JAR" tlc2.TLC -continue "$@"'
    else:
        return None
    shim = directory / "tlc2"
    shim.write_text(f"#!/usr/bin/env bash\n{body}\n", encoding="utf-8")
    shim.chmod(0o755)
    return directory


CONSTRAINT_LINE = re.compile(r"^\s*(ACTION_CONSTRAINTS?|CONSTRAINTS?)\b(.*)$")


def bounded_by(cfg_text: str) -> list[str]:
    """The state constraints a .cfg applies. TLC explores only the states they
    admit, so a `pass` under one is a verdict on that bounded space only."""
    names: list[str] = []
    collecting = False
    for raw in cfg_text.splitlines():
        line = raw.split("\\*", 1)[0].strip()
        if not line:
            continue
        found = CONSTRAINT_LINE.match(line)
        if found:
            collecting = True
            names += found.group(2).split()
        elif collecting and re.match(r"^[A-Za-z_]\w*$", line) and line.upper() != line:
            names.append(line)        # a name continued on the next line
        else:
            collecting = False
    return names


def observed_counts(results: dict[str, dict]) -> dict[str, int]:
    """Outcomes over a run. A bounded pass is its own column: summing it into
    `pass` overstates coverage (#497 review, finding 3)."""
    counts = {o: 0 for o in ("pass", "pass_bounded", "violation", "error", "timeout")}
    for r in results.values():
        key = "pass_bounded" if r["outcome"] == "pass" and r.get("bounded") else r["outcome"]
        counts[key] = counts.get(key, 0) + 1
    return counts


def run_tlc(model_dir: Path, module: str, cfg: str, keep_going: bool, timeout: int) -> dict:
    """One configuration through <model-dir>/run_tlc.sh, in a private copy.

    TLC writes `states/<second>` beside the spec, so two runs started in one
    second in one directory collide; a copy per run also keeps the tree clean.
    """
    started = time.monotonic()
    constraints = bounded_by((model_dir / cfg).read_text(encoding="utf-8", errors="replace"))
    bound = {"bounded": bool(constraints), "constraints": constraints}
    with tempfile.TemporaryDirectory(prefix="model-currency-") as tmp:
        work = Path(tmp) / "model"
        work.mkdir()
        for tla in model_dir.glob("*.tla"):
            shutil.copy2(tla, work / tla.name)
        shutil.copy2(model_dir / cfg, work / cfg)
        env = dict(os.environ)
        # TLC unpacks Naturals.tla and the other standard modules into
        # java.io.tmpdir and deletes them on exit. Runs sharing that directory
        # race: one in fifty-odd failed with "source file 'Naturals.tla' has
        # apparently been deleted". A JVM ignores TMPDIR on macOS.
        jvm_tmp = Path(tmp) / "jvm"
        jvm_tmp.mkdir()
        env["JAVA_TOOL_OPTIONS"] = f"{env.get('JAVA_TOOL_OPTIONS', '')} -Djava.io.tmpdir={jvm_tmp}".strip()
        if keep_going:
            shim_dir = Path(tmp) / "bin"
            shim_dir.mkdir()
            if _continue_shim(shim_dir) is None:
                return {"outcome": "error", "violated": [], "seconds": 0.0, "detail": "no tlc2 to wrap for -continue", **bound}
            env["PATH"] = f"{shim_dir}{os.pathsep}{env.get('PATH', '')}"
        try:
            proc = subprocess.run(
                ["bash", str(model_dir / "run_tlc.sh"), str(work / module), str(work / cfg)],
                capture_output=True, text=True, timeout=timeout, env=env,
            )
            out, code = proc.stdout + proc.stderr, proc.returncode
        except subprocess.TimeoutExpired as exc:
            out = (exc.stdout or b"").decode("utf-8", "replace") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
            return {"outcome": "timeout", "violated": [], "seconds": round(time.monotonic() - started, 1),
                    "detail": f"no verdict within {timeout}s", "states": _states(out), **bound}
    violated = sorted(set(
        re.findall(r"Invariant (\S+) is violated", out)
        + re.findall(r"Action property (\S+) is violated", out)
        + (["<temporal>"] if "Temporal properties were violated" in out else [])
        + (["<deadlock>"] if "Deadlock reached" in out else [])
    ))
    if violated:
        outcome = "violation"
    elif "No error has been found" in out and code == 0:
        outcome = "pass"
    else:
        outcome = "error"
    result = {"outcome": outcome, "violated": violated, "exit_code": code,
              "seconds": round(time.monotonic() - started, 1), "states": _states(out), **bound}
    if outcome == "error":
        result["detail"] = " | ".join(line.strip() for line in out.splitlines() if "rror" in line)[:400] or out[-400:]
    return result


def _states(out: str) -> int | None:
    found = re.findall(r"([\d,]+) distinct states found", out)
    return int(found[-1].replace(",", "")) if found else None


def judge(expectation: str, result: dict) -> tuple[bool, str]:
    match = EXPECTATION.match(expectation)
    if not match:
        return False, f"unreadable expectation {expectation!r}"
    if match.group(1):
        # A pass under a CONSTRAINT the declaration does not name is not a
        # pass over the whole space; it does not meet `pass` (review of #510, R3).
        if result["outcome"] == "pass" and result.get("bounded"):
            return False, ("an unbounded pass (the run is bounded by "
                           + ",".join(result.get("constraints") or []) + "; declare pass-bounded:<Constraint>)")
        return result["outcome"] == "pass", "pass"
    if match.group(6):
        named = match.group(7)
        wanted = "a pass bounded by " + (named or "a declared CONSTRAINT")
        if result["outcome"] != "pass" or not result.get("bounded"):
            return False, wanted
        return (named is None or named in (result.get("constraints") or [])), wanted
    if match.group(2):
        if result["outcome"] != "violation":
            return False, "a violation"
        if match.group(3) and match.group(3) not in result["violated"]:
            return False, f"a violation of {match.group(3)}"
        return True, "a violation"
    wanted = int(match.group(4))
    if match.group(5) and match.group(5) not in result["violated"]:
        return False, f"{wanted} violated, {match.group(5)} among them"
    return result["outcome"] == "violation" and len(result["violated"]) == wanted, f"{wanted} violated"


def run_tests(root: Path, model_dir: Path) -> dict:
    tests = model_dir / "tests"
    if not tests.is_dir():
        return {"status": "absent", "detail": f"{tests.relative_to(root)} does not exist"}
    command = ["uv", "run", "--with", "pytest", "pytest", str(tests.relative_to(root)), "-q"]
    proc = subprocess.run(command, cwd=root, capture_output=True, text=True)
    tail = (proc.stdout.strip().splitlines() or [""])[-1]
    counts = {word: int(n) for n, word in re.findall(r"(\d+) (passed|failed|error|errors|skipped)", tail)}
    return {"status": "passed" if proc.returncode == 0 else "failed", "command": " ".join(command),
            "exit_code": proc.returncode, "summary": tail, **counts}


def clause_d(root: Path, model_dir: Path, manifest: dict, rows: dict[str, dict], problems: list[str],
             run: bool, only: str | None, jobs: int, timeout: int) -> dict:
    modules = sorted(p.name for p in model_dir.glob("*.tla"))
    catalog_module = tla_name(str((manifest.get("model") or {}).get("tla") or "SkillManager.tla"))
    on_disk = sorted(p.name for p in model_dir.glob("*.cfg"))
    undeclared = [c for c in on_disk if c not in rows]
    unreadable = [c for c, row in rows.items() if not EXPECTATION.match(row["expectation"])]
    reading: dict = {
        "configs_on_disk": len(on_disk),
        "configs_declared": len(on_disk) - len(undeclared),
        "undeclared": undeclared,
        "declared_but_missing": sorted(set(rows) - set(on_disk)),
        "unreadable_expectations": sorted(unreadable),
        "manifest_problems": problems,
    }
    if not run:
        reading["tlc"] = "not run (--counts)"
        return reading

    selected = [c for c in on_disk if not only or re.search(only, c)]
    plan = []
    for cfg in selected:
        row = rows.get(cfg)
        module = row["module"] if row else infer_module(cfg, modules, catalog_module)
        probe = bool(row and row["expectation"].startswith("probe-"))
        plan.append((cfg, module, row, probe))

    def one(item):
        cfg, module, row, probe = item
        if module is None or not (model_dir / module).is_file():
            return cfg, {"outcome": "error", "violated": [], "seconds": 0.0, "detail": f"no module for {cfg}"}
        return cfg, run_tlc(model_dir, module, cfg, probe, timeout)

    results: dict[str, dict] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=jobs) as pool:
        for cfg, result in pool.map(one, plan):
            results[cfg] = result
            shown = result["outcome"] + (" (bounded: " + ",".join(result["constraints"]) + ")" if result.get("bounded") else "")
            print(f"  tlc {cfg}: {shown} {','.join(result['violated'])} ({result['seconds']}s)",
                  file=sys.stderr, flush=True)

    as_declared, not_as_declared = [], []
    for cfg, module, row, _probe in plan:
        result = results[cfg]
        result["module"] = module
        result["declared"] = row["expectation"] if row else None
        if row is None:
            continue
        ok, wanted = judge(row["expectation"], result)
        result["as_declared"] = ok
        if ok:
            as_declared.append(cfg)
        else:
            got = result["outcome"] + (" of " + ",".join(result["violated"]) if result["violated"] else "")
            not_as_declared.append(f"{cfg}: declared {row['expectation']}, wanted {wanted}, got {got}")
    reading.update({
        "configs_run": len(plan),
        "configs_as_declared": len(as_declared),
        "not_as_declared": not_as_declared,
        "observed": observed_counts(results),
        "results": results,
        "tests": run_tests(root, model_dir) if not only else {"status": "not run (--only)"},
    })
    return reading


# ------------------------------------------------------------------ report

def git_head(root: Path) -> str:
    proc = subprocess.run(["git", "rev-parse", "HEAD"], cwd=root, capture_output=True, text=True)
    return proc.stdout.strip() or "unknown"


def render(reading: dict) -> str:
    a, b, c, d = (reading[k] for k in ("a", "b", "c", "d"))
    lines = [
        f"model currency: {reading['model_dir']} at {reading['commit'][:12]}",
        f"(a) modules declared by the manifest: {a['modules_declared']} of {a['modules_on_disk']}",
    ]
    if a["undeclared"]:
        lines.append(f"    undeclared: {', '.join(a['undeclared'])}")
    if a["declared_but_missing"]:
        lines.append(f"    declared but not on disk: {', '.join(a['declared_but_missing'])}")
    lines.append(f"(b) removed behaviour still modelled: {b['removed_actions']} actions, {b['removed_variables']} variables")
    if b["actions"] or b["variables"]:
        lines.append(f"    {', '.join(b['actions'] + b['variables'])}")
    lines.append(f"(c) command families with no catalog entry: {c['families_uncovered']} of {c['families_in_src']}"
                 f" ({c['paths_uncovered']} of {c['paths_in_src']} command paths)")
    for family, paths in c["uncovered"].items():
        lines.append(f"    {family}: {', '.join(paths)}")
    if c["catalog_entries_without_command"]:
        lines.append(f"    catalog entries no command backs: {', '.join(c['catalog_entries_without_command'])}")
    if c["unresolved_subcommand_refs"]:
        lines.append(f"    unresolved in src: {', '.join(c['unresolved_subcommand_refs'])}")
    lines.append(f"(d) configurations declared: {d['configs_declared']} of {d['configs_on_disk']}")
    for key, label in (("declared_but_missing", "declared but not on disk"),
                       ("unreadable_expectations", "unreadable expectation"),
                       ("manifest_problems", "manifest"), ("undeclared", "undeclared")):
        if d[key]:
            shown = d[key] if len(d[key]) <= 6 else d[key][:6] + [f"... {len(d[key]) - 6} more"]
            lines.append(f"    {label}: {', '.join(shown)}")
    if "configs_run" in d:
        obs = d["observed"]
        lines.append(f"    TLC ran {d['configs_run']}: as declared {d['configs_as_declared']};"
                     f" observed pass {obs['pass']}, pass under a bound {obs['pass_bounded']},"
                     f" violation {obs['violation']},"
                     f" error {obs['error']}, timeout {obs['timeout']}")
        lines += [f"    NOT AS DECLARED {line}" for line in d["not_as_declared"]]
        lines.append(f"    tests: {d['tests'].get('summary') or d['tests'].get('detail') or d['tests']['status']}")
    else:
        lines.append(f"    TLC and tests: {d['tlc']}")
    return "\n".join(lines)


def targets_met(reading: dict) -> bool:
    a, b, c, d = (reading[k] for k in ("a", "b", "c", "d"))
    met = (a["modules_declared"] == a["modules_on_disk"] and not a["declared_but_missing"]
           and b["removed_actions"] == 0 and b["removed_variables"] == 0
           and c["families_uncovered"] == 0
           and d["configs_declared"] == d["configs_on_disk"] and not d["declared_but_missing"]
           and not d["unreadable_expectations"] and not d["manifest_problems"])
    if "configs_run" in d:
        met = met and d["configs_as_declared"] == d["configs_run"] and d["tests"]["status"] in ("passed", "not run (--only)")
    return met


def self_test() -> int:
    """Can the reading tell a bounded pass from a plain one? A fake run_tlc.sh
    answers "no error" for two configurations, one under a CONSTRAINT."""
    failures = []
    with tempfile.TemporaryDirectory(prefix="model-currency-selftest-") as tmp:
        model = Path(tmp)
        (model / "M.tla").write_text("---- MODULE M ----\n====\n")
        (model / "run_tlc.sh").write_text('echo "Model checking completed. No error has been found."\n'
                                          'echo "7 states generated, 5 distinct states found, 0 states left on queue."\n')
        (model / "plain.cfg").write_text("SPECIFICATION Spec\nINVARIANT Inv\n")
        (model / "bound.cfg").write_text("SPECIFICATION Spec\n\\* bounded\nCONSTRAINT Bound\n  Other\nINVARIANT Inv\n")
        results = {cfg: run_tlc(model, "M.tla", cfg, False, 60) for cfg in ("plain.cfg", "bound.cfg")}
        plain, bound = results["plain.cfg"], results["bound.cfg"]
        if plain["outcome"] != "pass" or plain.get("bounded") is not False:
            failures.append(f"plain.cfg: wanted an unbounded pass, got {plain}")
        if bound["outcome"] != "pass" or bound.get("bounded") is not True or bound.get("constraints") != ["Bound", "Other"]:
            failures.append(f"bound.cfg: wanted a pass marked bounded by Bound, Other; got {bound}")
        counts = observed_counts(results)
        if (counts["pass"], counts["pass_bounded"]) != (1, 1):
            failures.append(f"observed counts a bounded pass as a plain one: {counts}")
        # Review of #510 (R3): the gate, not only the reading. A bounded pass
        # meets only a declaration that names the bound.
        if judge("pass", bound)[0]:
            failures.append("an UNdeclared bounded pass meets a plain `pass` declaration")
        if not judge("pass", plain)[0]:
            failures.append("an unbounded pass no longer meets `pass`")
        if not judge("pass-bounded:Bound", bound)[0] or not judge("pass-bounded", bound)[0]:
            failures.append("a declared bounded pass does not meet `pass-bounded[:Bound]`")
        if judge("pass-bounded:Elsewhere", bound)[0]:
            failures.append("`pass-bounded:Elsewhere` is met by a run bounded by Bound, Other")
        if judge("pass-bounded", plain)[0]:
            failures.append("an unbounded pass meets a `pass-bounded` declaration")
    for line in failures:
        print("self-test FAIL " + line)
    print("self-test: " + ("ok" if not failures else f"{len(failures)} failure(s)"))
    return 1 if failures else 0


def main() -> int:
    if "--self-test" in sys.argv[1:]:
        return self_test()
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--model-dir", default="specs/program_model", help="default: specs/program_model")
    parser.add_argument("--counts", action="store_true", help="(a)-(c) and the declarations of (d); no TLC, no tests")
    parser.add_argument("--only", help="regex; run TLC only for matching .cfg names (and skip the tests)")
    parser.add_argument("--jobs", type=int, default=4, help="TLC runs at once (default 4)")
    parser.add_argument("--timeout", type=int, default=600, help="seconds per configuration (default 600)")
    parser.add_argument("--json", help="also write the full reading here")
    parser.add_argument("--check", action="store_true", help="exit 1 when a clause misses its target")
    args = parser.parse_args()

    model_dir = (ROOT / args.model_dir).resolve()
    if not model_dir.is_dir():
        sys.exit(f"no model directory at {model_dir}")
    manifest = load_manifest(model_dir)
    rows, problems = config_rows(manifest)
    reading = {
        "model_dir": str(model_dir.relative_to(ROOT)),
        "commit": git_head(ROOT),
        "a": clause_a(model_dir, manifest, rows),
        "b": clause_b(model_dir),
        "c": clause_c(ROOT, model_dir, manifest),
        "d": clause_d(ROOT, model_dir, manifest, rows, problems,
                      run=not args.counts, only=args.only, jobs=args.jobs, timeout=args.timeout),
    }
    reading["targets_met"] = targets_met(reading)
    print(render(reading))
    if args.json:
        out = Path(args.json)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(reading, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return 1 if args.check and not reading["targets_met"] else 0


if __name__ == "__main__":
    sys.exit(main())
