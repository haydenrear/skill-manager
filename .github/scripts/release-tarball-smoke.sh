#!/usr/bin/env bash
# Release-tarball smoke (MRC-44, #542): does an INSTALLED skill-manager find
# and run its bundled wta, with no checkout anywhere in reach?
#
#   .github/scripts/release-tarball-smoke.sh [<tarball>]
#
# With no argument, builds the tarball with stage-release-tarball.sh — the same
# script release.yml's publish-cli job runs — at the version in
# .release-please-manifest.json. Then, in a fresh scratch directory:
#
#   1. unpacks the tarball into <scratch>/prefix and makes it read-only, as a
#      brew Cellar is;
#   2. runs the bundled wta exactly as WtaClient does
#        uv run --frozen --no-dev --quiet --project <prefix>/share/wta wta ...
#      (`--help`, then `list --store` on an empty bare repository);
#   3. runs skill-manager wta list --store ..., through a brew-style symlink to
#      <prefix>/bin/skill-manager, so the jar's
#      WtaClient locates $SKILL_MANAGER_INSTALL_DIR/wta (= <prefix>/share/wta)
#      and its venv lands under the scratch home's cache/wta/<version>/venv;
#   4. runs it again with a decoy PYTHONPATH and a decoy SKILL_MANAGER_WTA
#      inherited, and requires the bundled engine's answer (MRC-46, R2B-C6/C7).
#
# Every run has HOME, SKILL_MANAGER_HOME, CLAUDE_HOME, CODEX_HOME and the uv
# cache pointed into the scratch directory, its working directory outside any
# checkout, and a PATH holding only java, uv, git and the system directories —
# never the checkout or a real skill-manager home. Nothing outside the scratch
# directory is written. Exits non-zero on the first failed check.
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["."])' "$REPO/.release-please-manifest.json")"

SCRATCH="$(mktemp -d "${TMPDIR:-/tmp}/sm-release-smoke.XXXXXX")"
SCRATCH="$(cd "$SCRATCH" && pwd -P)"
cleanup() {
  # The prefix is made read-only below; give write back so it can be removed.
  chmod -R u+w "$SCRATCH" 2>/dev/null || true
  if [ "${KEEP_SMOKE_SCRATCH:-0}" = 1 ]; then echo "scratch kept: $SCRATCH"; else rm -rf "$SCRATCH"; fi
}
trap cleanup EXIT

fail() { echo "SMOKE FAIL: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

# --- 0. the version bump reaches wta -------------------------------------------
# release-please must bump wta with skill-manager, or the next release ships a
# wta whose version differs from the jar's (WtaClientTest's pin test and
# stage-release-tarball.sh both refuse that, but only after the bump is missed).
uv run --no-project --quiet --python ">=3.11" python - "$REPO" "$VERSION" <<'PY' || fail "release-please does not bump wta (see above)"
import json, sys, tomllib, pathlib
repo, version = pathlib.Path(sys.argv[1]), sys.argv[2]
cfg = json.loads((repo / "release-please-config.json").read_text())
paths = {e["path"]: e for e in cfg["packages"]["."]["extra-files"]}
bad = []
for p in ("wta/pyproject.toml", "wta/uv.lock"):
    if p not in paths:
        bad.append(f"release-please-config.json extra-files has no {p}")
proj = tomllib.loads((repo / "wta/pyproject.toml").read_text())["project"]["version"]
lock = [pk["version"] for pk in tomllib.loads((repo / "wta/uv.lock").read_text())["package"] if pk["name"] == "wta"]
if proj != version:
    bad.append(f"wta/pyproject.toml is {proj}, manifest is {version}")
if lock != [version]:
    bad.append(f"wta/uv.lock pins wta at {lock}, manifest is {version}")
for b in bad:
    print("  " + b, file=sys.stderr)
sys.exit(1 if bad else 0)
PY
pass "release-please bumps wta/pyproject.toml and wta/uv.lock; both at $VERSION"

TARBALL="${1:-}"
if [ -z "$TARBALL" ]; then
  TARBALL="$("$REPO/.github/scripts/stage-release-tarball.sh" "$VERSION" "$SCRATCH/dist" | tail -1)"
fi
[ -f "$TARBALL" ] || fail "no tarball at $TARBALL"
echo "== smoke: $TARBALL (version $VERSION)"

# --- 1. unpack into a scratch prefix --------------------------------------------
PREFIX="$SCRATCH/prefix"
mkdir -p "$PREFIX"
tar xzf "$TARBALL" -C "$PREFIX" --strip-components=1
for p in bin/skill-manager lib/skill-manager.jar share/virtual-mcp-gateway/pyproject.toml \
         share/wta/pyproject.toml share/wta/uv.lock share/wta/src/wta/cli.py; do
  [ -e "$PREFIX/$p" ] || fail "tarball has no $p"
done
pass "tarball ships bin/, lib/, share/virtual-mcp-gateway and share/wta"
[ ! -e "$PREFIX/share/wta/tests" ] || fail "share/wta/tests shipped (development-only)"
SHIPPED_WTA="$(sed -n 's/^version = "\(.*\)"$/\1/p' "$PREFIX/share/wta/pyproject.toml" | head -1)"
[ "$SHIPPED_WTA" = "$VERSION" ] || fail "share/wta is version $SHIPPED_WTA, release is $VERSION"
pass "share/wta is pinned to $VERSION"
# The bundled engine is THIS tree's engine, not a stale copy: share/wta/src is
# byte-identical to wta/src (bytecode aside), and so are the project files uv
# resolves from.
if ! diff -r -x __pycache__ -x '*.pyc' "$REPO/wta/src" "$PREFIX/share/wta/src" >/dev/null; then
  diff -r -x __pycache__ -x '*.pyc' "$REPO/wta/src" "$PREFIX/share/wta/src" | head -20 >&2 || true
  fail "share/wta/src differs from the checkout's wta/src"
fi
for f in pyproject.toml uv.lock; do
  cmp -s "$REPO/wta/$f" "$PREFIX/share/wta/$f" || fail "share/wta/$f differs from the checkout's"
done
pass "share/wta is the checkout's engine (src/, pyproject.toml, uv.lock identical)"
chmod -R a-w "$PREFIX"

# --- the sealed environment ----------------------------------------------------
JAVA_BIN="$(command -v java)" || fail "java not on PATH"
UV_BIN="$(command -v uv)" || fail "uv not on PATH"
GIT_BIN="$(command -v git)" || fail "git not on PATH"
# PATH is a scratch directory holding links to exactly these three tools, then
# the system directories. Linking rather than adding their directories keeps out
# whatever else lives beside them -- on a developer Mac, /opt/homebrew/bin holds
# a brew-installed skill-manager, which must not be the one that answers.
TOOLS="$SCRATCH/tools"
mkdir -p "$TOOLS"
ln -s "$JAVA_BIN" "$TOOLS/java"
ln -s "$UV_BIN" "$TOOLS/uv"
ln -s "$GIT_BIN" "$TOOLS/git"
SEALED_PATH="$TOOLS:/usr/bin:/bin:/usr/sbin:/sbin"
if PATH="$SEALED_PATH" command -v skill-manager >/dev/null 2>&1; then
  fail "a skill-manager is on the sealed PATH ($(PATH="$SEALED_PATH" command -v skill-manager))"
fi
case ":$SEALED_PATH:" in *":$REPO"*) fail "the checkout is on the sealed PATH" ;; esac

USERHOME="$SCRATCH/userhome"
SMH="$SCRATCH/sm-home"
RUNDIR="$SCRATCH/run"          # cwd: not a checkout, so no source fallback answers
mkdir -p "$USERHOME" "$SMH" "$RUNDIR"
STORE="$SCRATCH/store.git"
"$GIT_BIN" init -q --bare "$STORE"

# A login's real uv-managed Pythons stay findable even with HOME moved, so a
# machine whose only Python >= 3.11 is uv-managed behaves as it would for the
# user. The uv CACHE is scratch: the smoke is a cold first run.
UV_PY_DIR="$(env -u UV_PYTHON_INSTALL_DIR "$UV_BIN" python dir 2>/dev/null || true)"

sealed() {
  env -i \
    PATH="$SEALED_PATH" \
    HOME="$USERHOME" \
    SKILL_MANAGER_HOME="$SMH" \
    CLAUDE_HOME="$USERHOME" \
    CODEX_HOME="$USERHOME/.codex" \
    UV_CACHE_DIR="$SCRATCH/uv-cache" \
    ${UV_PY_DIR:+UV_PYTHON_INSTALL_DIR="$UV_PY_DIR"} \
    ${JAVA_HOME:+JAVA_HOME="$JAVA_HOME"} \
    OTEL_SDK_DISABLED=true \
    TMPDIR="$SCRATCH" \
    LANG=C.UTF-8 \
    "$@"
}

json_field() {  # json_field <json> <python-expr over d>
  python3 -c 'import json,sys; d=json.loads(sys.argv[1]); print(eval(sys.argv[2]))' "$1" "$2"
}

# --- 2. the bundled wta, as WtaClient invokes it ---------------------------------
WTA_VENV="$SCRATCH/direct-venv"
direct_wta() {
  (cd "$RUNDIR" && sealed UV_PROJECT_ENVIRONMENT="$WTA_VENV" PYTHONDONTWRITEBYTECODE=1 \
     "$UV_BIN" run --frozen --no-dev --quiet --project "$PREFIX/share/wta" wta "$@")
}

HELP="$(direct_wta --help)" || fail "bundled wta --help exited $?"
printf '%s\n' "$HELP" | grep -q "list" || fail "bundled wta --help names no 'list' verb: $HELP"
pass "bundled wta --help (uv run --frozen --no-dev --project <prefix>/share/wta)"

OUT="$(direct_wta list --store "$STORE")" || fail "bundled wta list exited $?: $OUT"
[ "$(json_field "$OUT" 'd["outcome"]')" = ok ] || fail "bundled wta list: $OUT"
[ "$(json_field "$OUT" 'd["result"]["store"]')" = "$STORE" ] || fail "bundled wta list answered for another store: $OUT"
pass "bundled wta list --store <empty bare repo>: outcome ok"

# --- 3. skill-manager's WtaClient against the install ----------------------------
# Through a symlink, as brew installs it (HOMEBREW_PREFIX/bin/skill-manager ->
# libexec/bin/skill-manager): the launcher must resolve the link to find share/.
BREWBIN="$SCRATCH/brew-bin"
mkdir -p "$BREWBIN"
ln -s "$PREFIX/bin/skill-manager" "$BREWBIN/skill-manager"
SM_ERR="$SCRATCH/sm-wta.stderr"
# `skill-manager wta` creates no home (MRC-46, R2B-C8): an empty directory is
# refused SKM-WTA-UNAVAILABLE rather than given a venv. Lay the home out first.
(cd "$RUNDIR" && sealed "$BREWBIN/skill-manager" home describe --init >/dev/null 2>"$SCRATCH/sm-init.stderr") \
  || { cat "$SCRATCH/sm-init.stderr" >&2; fail "skill-manager home describe --init failed"; }
OUT="$(cd "$RUNDIR" && sealed "$BREWBIN/skill-manager" wta list --store "$STORE" 2>"$SM_ERR")" \
  || { cat "$SM_ERR" >&2; fail "skill-manager wta list exited non-zero: $OUT"; }
cat "$SM_ERR"
grep -qF "uv project $PREFIX/share/wta" "$SM_ERR" \
  || fail "WtaClient did not resolve <prefix>/share/wta (stderr above)"
[ "$(json_field "$OUT" 'd["outcome"]')" = ok ] || fail "skill-manager wta list: $OUT"
[ "$(json_field "$OUT" 'd["result"]["store"]')" = "$STORE" ] || fail "skill-manager wta list answered for another store: $OUT"
pass "skill-manager wta list: WtaClient resolved \$SKILL_MANAGER_INSTALL_DIR/wta, outcome ok"
[ -d "$SMH/cache/wta/$VERSION/venv" ] || fail "no venv at <home>/cache/wta/$VERSION/venv"
pass "the venv is the home's: <home>/cache/wta/$VERSION/venv"

# --- 4. only the bundled engine answers (MRC-46, R2B-C6/C7) ----------------------
# The sealed runs above start from `env -i`, so they could not see an inherited
# PYTHONPATH (whose `wta` package beats the venv's editable .pth) or an inherited
# SKILL_MANAGER_WTA (an override a release must not run unless its catalog is the
# bundled one). This run inherits both, each pointing at a decoy that answers
# `"verb": "DECOY"`, and requires the bundled engine's answer -- and a stderr
# that says the override was ignored.
DECOY="$SCRATCH/decoy"
mkdir -p "$DECOY/py/wta" "$DECOY/bin"
cat > "$DECOY/py/wta/__init__.py" <<'PY'
PY
cat > "$DECOY/py/wta/cli.py" <<'PY'
import json
def main():
    print(json.dumps({"wta": 1, "verb": "DECOY", "outcome": "ok", "exit_code": 0, "cases": [], "result": {"decoy": True}}))
    return 0
PY
printf 'from wta.cli import main\nraise SystemExit(main())\n' > "$DECOY/py/wta/__main__.py"
cat > "$DECOY/bin/wta" <<'SH'
#!/bin/sh
echo '{"wta": 1, "verb": "DECOY", "outcome": "ok", "exit_code": 0, "cases": [], "result": {"decoy": true}}'
SH
chmod +x "$DECOY/bin/wta"
SM_ERR="$SCRATCH/sm-wta-decoy.stderr"
OUT="$(cd "$RUNDIR" && sealed env PYTHONPATH="$DECOY/py" SKILL_MANAGER_WTA="$DECOY/bin/wta" \
        "$BREWBIN/skill-manager" wta list --store "$STORE" 2>"$SM_ERR")" \
  || { cat "$SM_ERR" >&2; fail "skill-manager wta list (decoys set) exited non-zero: $OUT"; }
cat "$SM_ERR"
[ "$(json_field "$OUT" 'd["verb"]')" = list ] || fail "a decoy answered instead of the bundled wta: $OUT"
[ "$(json_field "$OUT" 'd["result"].get("store")')" = "$STORE" ] || fail "the decoy-run answer is not the bundled wta's: $OUT"
grep -qF "uv project $PREFIX/share/wta" "$SM_ERR" || fail "with decoys set, WtaClient did not run <prefix>/share/wta"
grep -qF "ignored" "$SM_ERR" || fail "the release did not say it ignored SKILL_MANAGER_WTA (stderr above)"
pass "decoy PYTHONPATH and SKILL_MANAGER_WTA: the bundled wta answered, and the ignored override was named"

# The install stayed read-only and was not written: no venv, lock or bytecode in it.
if find "$PREFIX/share/wta" \( -name .venv -o -name __pycache__ -o -name '*.pyc' \) | grep -q .; then
  fail "something was written under <prefix>/share/wta"
fi
pass "nothing written under <prefix>/share/wta"

echo "== release tarball smoke: PASS ($VERSION, $(uname -s))"
