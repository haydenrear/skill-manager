#!/usr/bin/env bash
set -euo pipefail

# Two forms:
#
#   run_tlc.sh SPEC.tla MC.cfg   one configuration; TLC's own output and exit code.
#   run_tlc.sh MODULE            every MODULE.cfg and MODULE_*.cfg beside this
#                                script, each judged against the expectation its
#                                row in spec_manifest.yaml declares (pass,
#                                regression-fails:<Name>, finding-fails:<Name>,
#                                probe-N-violations[:<Name>]). One line per
#                                configuration; exits non-zero if any did not
#                                behave as declared. Full TLC output goes to
#                                $RUN_TLC_LOG_DIR (default: a new temp directory).
#                                A row that also carries `slow: <note>` is
#                                skipped (SKIPPED SLOW, not a failure) unless
#                                RUN_TLC_SLOW=1.
#
# The second form is the declared local signal of a slice module, e.g.
# `specs/program_model/run_tlc.sh AnnounceThenDelete` (step 2e, #463).

tlc_cmd() {
  if command -v tlc2 >/dev/null 2>&1; then
    echo "tlc2"
    return
  fi
  local skill_home="${SKILL_MANAGER_HOME:-$HOME/.skill-manager}"
  if [ -x "$skill_home/bin/cli/tlc2" ]; then
    echo "$skill_home/bin/cli/tlc2"
    return
  fi
  if [ -n "${TLA2TOOLS_JAR:-}" ]; then
    echo "java -cp $TLA2TOOLS_JAR tlc2.TLC"
    return
  fi
  echo "tlc2 was not found. Install spec-double-compiler with skill-manager, add tlc2 to PATH, or set TLA2TOOLS_JAR." >&2
  return 1
}

if [ "$#" -eq 1 ]; then
  module="$(basename "${1%.tla}")"
  here="$(cd "$(dirname "$0")" && pwd)"
  manifest="$here/spec_manifest.yaml"
  if [ ! -f "$here/$module.tla" ]; then
    echo "spec not found: $here/$module.tla" >&2
    exit 1
  fi
  tlc="$(tlc_cmd)"
  log_dir="${RUN_TLC_LOG_DIR:-$(mktemp -d "${TMPDIR:-/tmp}/run-tlc-$module.XXXXXX")}"
  mkdir -p "$log_dir"
  shopt -s nullglob
  failed=0
  ran=0
  for cfg_path in "$here/$module.cfg" "$here/${module}"_*.cfg; do
    [ -f "$cfg_path" ] || continue
    cfg="$(basename "$cfg_path")"
    expectation="$(grep -E "cfg: *$cfg *," "$manifest" | head -1 \
      | sed -E 's/.*expectation: *"?([^"}]*)"?.*/\1/' | tr -d ' ')"
    if [ -z "$expectation" ]; then
      echo "UNDECLARED       $cfg (no row in spec_manifest.yaml)"
      failed=1
      continue
    fi
    if grep -E "cfg: *$cfg *," "$manifest" | head -1 | grep -q "slow:" \
       && [ "${RUN_TLC_SLOW:-0}" != 1 ]; then
      echo "SKIPPED SLOW     $cfg declared=$expectation (set RUN_TLC_SLOW=1 to run it)"
      continue
    fi
    flags=()
    case "$expectation" in probe-*) flags=(-continue) ;; esac
    # A private copy per run: TLC writes states/ beside the spec, and its
    # standard modules into java.io.tmpdir.
    work="$(mktemp -d "${TMPDIR:-/tmp}/run-tlc-work.XXXXXX")"
    cp "$here"/*.tla "$cfg_path" "$work/"
    log="$log_dir/${cfg%.cfg}.out"
    started=$(date +%s)
    set +e
    (cd "$work" && JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.io.tmpdir=$work" \
      $tlc ${flags[@]+"${flags[@]}"} -config "$cfg" "$module.tla") >"$log" 2>&1
    code=$?
    set -e
    rm -rf "$work"
    seconds=$(( $(date +%s) - started ))
    ran=$((ran + 1))
    violated="$(grep -oE "Invariant [A-Za-z0-9_]+ is violated" "$log" | awk '{print $2}' \
      | sort -u | paste -sd, - || true)"
    states="$(grep -oE "[0-9,]+ distinct states found" "$log" | tail -1 | awk '{print $1}' || true)"
    if [ -n "$violated" ]; then outcome="violation"
    elif [ "$code" -eq 0 ] && grep -q "No error has been found" "$log"; then outcome="pass"
    else outcome="error"
    fi
    ok=0
    case "$expectation" in
      pass) [ "$outcome" = pass ] && ok=1 ;;
      regression-fails*|finding-fails*)
        name="${expectation#*:}"
        if [ "$outcome" = violation ] && \
           { [ "$name" = "$expectation" ] || [[ ",$violated," == *",$name,"* ]]; }; then ok=1; fi ;;
      probe-*)
        want="$(echo "$expectation" | sed -E 's/probe-([0-9]+)-violations.*/\1/')"
        got="$(echo "$violated" | tr ',' '\n' | grep -c . || true)"
        [ "$outcome" = violation ] && [ "$got" -eq "$want" ] && ok=1 ;;
    esac
    verdict="AS DECLARED"
    if [ "$ok" -ne 1 ]; then verdict="NOT AS DECLARED"; failed=1; fi
    printf '%-16s %s declared=%s got=%s%s distinct_states=%s seconds=%s\n' \
      "$verdict" "$cfg" "$expectation" "$outcome" "${violated:+ ($violated)}" "${states:-?}" "$seconds"
  done
  echo "configurations run: $ran; TLC logs: $log_dir"
  if [ "$ran" -eq 0 ]; then
    echo "no configuration for $module" >&2
    exit 1
  fi
  exit "$failed"
fi

if [ "$#" -ne 2 ]; then
  echo "usage: $0 SPEC.tla MC.cfg | $0 MODULE" >&2
  exit 2
fi

spec_path="$1"
cfg_path="$2"

if [ ! -f "$spec_path" ]; then
  echo "spec not found: $spec_path" >&2
  exit 1
fi

if [ ! -f "$cfg_path" ]; then
  echo "config not found: $cfg_path" >&2
  exit 1
fi

spec_dir="$(cd "$(dirname "$spec_path")" && pwd)"
spec_file="$(basename "$spec_path")"
cfg_file="$(basename "$cfg_path")"

cd "$spec_dir"

if command -v tlc2 >/dev/null 2>&1; then
  exec tlc2 -config "$cfg_file" "$spec_file"
fi

skill_home="${SKILL_MANAGER_HOME:-$HOME/.skill-manager}"
skill_tlc2="$skill_home/bin/cli/tlc2"
if [ -x "$skill_tlc2" ]; then
  exec "$skill_tlc2" -config "$cfg_file" "$spec_file"
fi

if [ -n "${TLA2TOOLS_JAR:-}" ]; then
  exec java -cp "$TLA2TOOLS_JAR" tlc2.TLC -config "$cfg_file" "$spec_file"
fi

echo "tlc2 was not found. Install spec-double-compiler with skill-manager, add tlc2 to PATH, or set TLA2TOOLS_JAR." >&2
exit 1
