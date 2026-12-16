#!/bin/bash
# Post-change readings on the fixture the baseline graph run left behind.
set -u
W="$1"   # the skill-manager checkout
F="$2"   # <env.prepared home>/session-hooks/status-names-owning-home, left by the baseline run
U=$F/user
OUT="$3"  # an empty scratch directory
PY=$(command -v python3.13 || command -v python3.12 || command -v python3.11)
tiers="root:$U/.skill-manager:$U project:$U/work/proj/.skill-manager:$U/work/proj worktree:$U/work/proj-wt/.skill-manager:$U/work/proj-wt"
sm() { home=$1; shift
  env -i PATH="$PATH" HOME="$U" SKILL_MANAGER_HOME="$home" CLAUDE_HOME="$U" CLAUDE_CONFIG_DIR="$U/.claude" CODEX_HOME="$U/.codex" GEMINI_HOME="$U" \
    JAVA_TOOL_OPTIONS="-Duser.home=$U -Dskill-manager.harness-cli.disabled=true -Djava.net.preferIPv6Addresses=true" \
    "$W/skill-manager" "$@" 2>"$OUT/last.stderr"; }
for t in $tiers; do IFS=: read name home dir <<<"$t"
  sm "$home" home refresh-plugins --home "$home" --json > "$OUT/refresh-$name.json"; echo "refresh $name rc=$?"
done
for t in $tiers; do IFS=: read name home dir <<<"$t"
  sm "$home" home refresh-plugins --report --json --dir "$dir" --claude-config-dir "$U/.claude" --codex-home "$U/.codex" > "$OUT/report-$name.json"; echo "report $name rc=$?"
  cp "$W/.skill-manager/plugins/tla-spec-dev/hooks/"*.sh "$home/plugins/tla-spec-dev/hooks/"
done
for t in $tiers; do IFS=: read name home dir <<<"$t"
  root=$(jq -r '[.hooks[]|select(.agent=="claude" and .skt and .event=="SessionStart")][0].pluginRoot' "$OUT/report-$name.json")
  for load in 1 2; do
    trace="$OUT/trace-$name-$load"; rm -f "$trace"
    (cd "$dir" && printf '{"session_id":"post-%s","cwd":"%s","hook_event_name":"SessionStart","source":"startup"}' "$name" "$dir" | \
      env -i HOME="$U" PATH="$U/.skill-manager/bin/cli:$(dirname "$PY"):/usr/bin:/bin" SKT_PYTHON="$PY" CLAUDE_PLUGIN_ROOT="$root" TMPDIR="$F/tmp" SESSION_HOOKS_SKT_TRACE="$trace" \
      bash "$root/hooks/skt-session-start.sh" > "$OUT/hook-$name-$load.stdout"; echo "hook $name load $load rc=$? bytes=$(wc -c < "$OUT/hook-$name-$load.stdout" | tr -d ' ') skt_ran_from=$(sort -u "$trace" 2>/dev/null | tr '\n' ' ') pluginRoot=$root")
  done
  grep '^home ' "$OUT/hook-$name-1.stdout" | cut -c1-240
done
