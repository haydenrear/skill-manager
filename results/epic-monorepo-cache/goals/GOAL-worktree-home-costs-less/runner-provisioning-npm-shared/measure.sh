#!/bin/bash
# MRC-15 side measurement: does the npm class in mode `shared` remove the
# per-home cost of provisioning the mono-repo build runner for a SECOND home?
#
# Two arms on one dedicated APFS volume, each with a root home and a home
# cloned from it:
#   private: no cache description (npm resolves private by default)
#   shared:  `cache set npm shared` in the root home before provisioning, and
#            in the clone before provisioning (stated in the home's own layer)
# Reading: free-space delta (sync; df -kP) and wall time of `repo provision`.
# Raw build of the checkout, scratch homes, scratch agent homes, scratch
# SKILL_MANAGER_SHARED_STORE; no real home is read or written.
set -uo pipefail
W=${W:?worktree}
VOL=${VOL:?mounted volume}
OUT=${OUT:?output dir}
SM="$W/skill-manager"
mkdir -p "$OUT"
free() { sync; df -kP "$VOL" | awk 'NR==2{print $4}'; }
now_ms() { python3 -c 'import time;print(int(time.time()*1000))'; }

sm() { # sm <label> <store> args...
  local label=$1 store=$2; shift 2
  local ws; ws=$(dirname "$store")
  env -u SKILL_MANAGER_HOME \
    SKILL_MANAGER_HOME="$store" SKILL_MANAGER_INSTALL_DIR="$W" \
    CLAUDE_HOME="$ws" CLAUDE_CONFIG_DIR="$ws/.claude" CODEX_HOME="$ws/.codex" GEMINI_HOME="$ws/.gemini" \
    SKILL_MANAGER_SHARED_STORE="$VOL/shared-store" \
    UV_CACHE_DIR="$VOL/pkg/uv" npm_config_cache="$VOL/pkg/npm" PIP_CACHE_DIR="$VOL/pkg/pip" \
    MOON_TELEMETRY=false JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true" \
    "$SM" "$@" > "$OUT/$label.log" 2>&1
  echo $?
}
step() { # step <label> <store> args... -> prints "label exit wall_ms df_delta_kib"
  local label=$1 before after t0 t1 rc
  before=$(free); t0=$(now_ms)
  rc=$(sm "$@")
  t1=$(now_ms); after=$(free)
  echo "$label exit=$rc wall_ms=$((t1-t0)) df_delta_kib=$((before-after)) load=$(sysctl -n vm.loadavg | awk '{print $2}')" | tee -a "$OUT/steps.txt"
}
ws() { mkdir -p "$1/.claude" "$1/.codex" "$1/.gemini" "$1/.skill-manager"; cat > "$1/.skill-manager/policy.toml" <<'P'
require_confirmation = false
[install]
require_confirmation_for_hooks = false
require_confirmation_for_mcp = false
require_confirmation_for_cli_deps = false
require_confirmation_for_executable_commands = false
P
}

# ---- fixture: the agentic-cache graph's ac-mono shape, with no build run here
FX="$VOL/fixture"
mkdir -p "$FX/.moon" "$FX/payload/src" "$FX/skills/ac-mono-skill"
cat > "$FX/skill-manager-repo.toml" <<'T'
[repo]
name = "ac-mono"
version = "0.1.0"
description = "MRC-15 side measurement fixture."
members = ["skills/*"]

[build]
runner = "moon"
version = "2.6.8"
T
printf '.moon/cache/\npayload/out/\n' > "$FX/.gitignore"
printf "projects:\n  payload: 'payload'\nexperiments:\n  casOutputsCache: true\ncache:\n  unstable_sharedWorktreeCache: true\n" > "$FX/.moon/workspace.yml"
printf "language: 'bash'\ntasks:\n  build:\n    command: 'sh build.sh'\n    inputs:\n      - 'build.sh'\n      - 'src/**/*'\n    outputs:\n      - 'out'\n" > "$FX/payload/moon.yml"
echo "the one declared input" > "$FX/payload/src/input.txt"
printf '#!/bin/sh\nset -eu\nrm -rf out\nmkdir -p out\necho built > out/payload.txt\n' > "$FX/payload/build.sh"
printf -- '---\nname: ac-mono-skill\ndescription: fixture member. Holds nothing.\n---\n\n# ac-mono-skill\n' > "$FX/skills/ac-mono-skill/SKILL.md"
printf 'skill_references = []\n\n[skill]\nname = "ac-mono-skill"\nversion = "0.1.0"\n' > "$FX/skills/ac-mono-skill/skill-manager.toml"
( cd "$FX" && git init -q -b main && git add -A && git -c user.email=fixture@skillmanager.local -c user.name=fixture commit -q -m ac-mono )

: > "$OUT/steps.txt"
echo "idle: $(free) $(free) $(free)" | tee -a "$OUT/steps.txt"
for arm in private shared; do
  R="$VOL/$arm/root"; C="$VOL/$arm/second"
  ws "$R"; mkdir -p "$C/.claude" "$C/.codex" "$C/.gemini"
  step "$arm-root-install" "$R/.skill-manager" install "file:$FX" --yes
  sm "$arm-root-gateway-down" "$R/.skill-manager" gateway down >/dev/null
  if [ "$arm" = shared ]; then step "$arm-root-cache-set" "$R/.skill-manager" cache set npm shared --home "$R/.skill-manager"; fi
  step "$arm-root-provision" "$R/.skill-manager" repo provision ac-mono
  sm "$arm-root-describe" "$R/.skill-manager" cache describe --json --home "$R/.skill-manager" >/dev/null
  step "$arm-second-home-clone" "$R/.skill-manager" home clone --from "$R/.skill-manager" --to "$C/.skill-manager"
  sm "$arm-second-describe-after-clone" "$C/.skill-manager" cache describe --json --home "$C/.skill-manager" >/dev/null
  if [ "$arm" = shared ]; then step "$arm-second-cache-set" "$C/.skill-manager" cache set npm shared --home "$C/.skill-manager"; fi
  step "$arm-second-provision" "$C/.skill-manager" repo provision ac-mono
  sm "$arm-second-describe" "$C/.skill-manager" cache describe --json --home "$C/.skill-manager" >/dev/null
  sm "$arm-second-report" "$C/.skill-manager" cache report --json --home "$C/.skill-manager" >/dev/null
  sm "$arm-second-repo-show" "$C/.skill-manager" repo show ac-mono --json >/dev/null
  for h in "$R" "$C"; do
    echo "shape $arm $(basename "$h"): npm=$(stat -f '%HT' "$h/.skill-manager/npm" 2>/dev/null) npm/ac-mono=$(stat -f '%HT' "$h/.skill-manager/npm/ac-mono" 2>/dev/null) link=$(readlink "$h/.skill-manager/npm/ac-mono" 2>/dev/null | sed "s#$VOL#<vol>#")" | tee -a "$OUT/steps.txt"
  done
  echo "store entries after $arm: $(ls "$VOL/shared-store" 2>/dev/null | tr '\n' ' ')" | tee -a "$OUT/steps.txt"
done
find "$VOL/shared-store" -maxdepth 3 2>/dev/null | sed "s#$VOL#<vol>#" | head -40 >> "$OUT/steps.txt"
