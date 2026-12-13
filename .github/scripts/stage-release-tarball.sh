#!/usr/bin/env bash
# Build the skill-manager release tarball: the ONE staging recipe.
#
#   .github/scripts/stage-release-tarball.sh <version> [<out-dir>]
#
# release.yml's publish-cli job and ci.yml's release-tarball-smoke job both
# call this, so the tarball the smoke unpacks is the tarball a release ships
# (MRC-44, #542). Before MRC-44 the recipe was inline YAML in release.yml and
# shipped only virtual-mcp-gateway under share/; an installed skill-manager had
# no wta, and WtaClient's $SKILL_MANAGER_INSTALL_DIR/wta probe found nothing.
#
# Run from a checkout (the repository root is found from this script's path).
# Needs java 21 and jbang on PATH, plus rsync and tar. Writes, under <out-dir>
# (default: the repository root):
#
#   skill-manager-<version>.tar.gz          the release asset
#   skill-manager-<version>.tar.gz.sha256   its checksum line
#
# and prints the tarball's absolute path as the LAST line of stdout.
#
# Layout of the tarball, which brew installs under libexec/:
#
#   skill-manager-<version>/bin/skill-manager    launcher: exports
#                                                SKILL_MANAGER_INSTALL_DIR=<stage>/share
#   skill-manager-<version>/lib/skill-manager.jar
#   skill-manager-<version>/share/virtual-mcp-gateway/   uv project (gateway up)
#   skill-manager-<version>/share/wta/                   uv project (WtaClient)
set -euo pipefail

VERSION="${1:?usage: stage-release-tarball.sh <version> [<out-dir>]}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="${2:-$REPO}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"

# The bundled wta is pinned to this skill-manager's version (WtaClient keys its
# venv by it, and release-please bumps both). A tarball whose wta says another
# version is refused here rather than shipped.
WTA_VERSION="$(sed -n 's/^version = "\(.*\)"$/\1/p' "$REPO/wta/pyproject.toml" | head -1)"
if [ "$WTA_VERSION" != "$VERSION" ]; then
  echo "stage-release-tarball: wta/pyproject.toml is version '$WTA_VERSION', the release is '$VERSION'." >&2
  echo "  release-please bumps wta/pyproject.toml and wta/uv.lock with skill-manager (release-please-config.json extra-files)." >&2
  exit 1
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/sm-stage.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

echo "== building the CLI fatjar"
(cd "$REPO" && jbang export fatjar --force -O "$WORK/skill-manager.jar" SkillManager.java)

STAGE_NAME="skill-manager-${VERSION}"
STAGE="$WORK/$STAGE_NAME"
mkdir -p "$STAGE/bin" "$STAGE/lib" "$STAGE/share"

# Brew-installable launcher — calls java -jar directly, no jbang at runtime.
# Resolves through symlinks so HOMEBREW_PREFIX/bin/skill-manager → libexec/bin/skill-manager works.
cat > "$STAGE/bin/skill-manager" <<'EOS'
#!/usr/bin/env bash
set -e
SRC="${BASH_SOURCE[0]}"
while [ -L "$SRC" ]; do
  TGT="$(readlink "$SRC")"
  case "$TGT" in /*) SRC="$TGT" ;; *) SRC="$(dirname "$SRC")/$TGT" ;; esac
done
DIR="$(cd "$(dirname "$SRC")/.." && pwd)"
export SKILL_MANAGER_INSTALL_DIR="$DIR/share"
exec java -jar "$DIR/lib/skill-manager.jar" "$@"
EOS
chmod +x "$STAGE/bin/skill-manager"

cp "$WORK/skill-manager.jar" "$STAGE/lib/"

PY_EXCLUDES=(--exclude='.venv' --exclude='__pycache__' --exclude='.pytest_cache'
             --exclude='.hypothesis' --exclude='*.pyc')

# The gateway source tree (uv-managed). Users get uv via `depends_on "uv"` in
# the brew formula and `uv sync` runs lazily the first time `skill-manager
# gateway up` is invoked.
rsync -a "${PY_EXCLUDES[@]}" "$REPO/virtual-mcp-gateway" "$STAGE/share/"

# wta, the worktree engine (uv-managed). WtaClient runs it as
#   uv run --frozen --no-dev --quiet --project <stage>/share/wta wta ...
# with UV_PROJECT_ENVIRONMENT=<home>/cache/wta/<version>/venv, so nothing is
# written under share/. wta has no runtime dependencies and builds with uv's
# built-in uv_build backend, so its first run needs no network unless the
# machine has no Python >= 3.11 for uv to use (see wta/README.md, "Shipped
# with skill-manager"). Its tests and tools are development-only: not shipped.
rsync -a "${PY_EXCLUDES[@]}" --exclude='/wta/tests' --exclude='/wta/tools' \
    "$REPO/wta" "$STAGE/share/"
for f in pyproject.toml uv.lock README.md src/wta/cli.py; do
  [ -f "$STAGE/share/wta/$f" ] || { echo "stage-release-tarball: share/wta/$f missing" >&2; exit 1; }
done

[ -f "$REPO/README.md" ] && cp "$REPO/README.md" "$STAGE/"
[ -f "$REPO/LICENSE" ] && cp "$REPO/LICENSE" "$STAGE/" || true

TARBALL="$OUT/${STAGE_NAME}.tar.gz"
tar czf "$TARBALL" -C "$WORK" "$STAGE_NAME"
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$OUT" && sha256sum "${STAGE_NAME}.tar.gz") | tee "$TARBALL.sha256"
else
  (cd "$OUT" && shasum -a 256 "${STAGE_NAME}.tar.gz") | tee "$TARBALL.sha256"
fi
echo "$TARBALL"
