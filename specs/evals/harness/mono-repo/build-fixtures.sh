#!/usr/bin/env bash
# BUILD THE MONO-REPO EVAL FIXTURES FOR REAL, AND RECORD WHAT THE CLI PRINTED.
#
#   build-fixtures.sh <scratch-root>                    every scenario
#   build-fixtures.sh <scratch-root> publish cheap      some of them
#   build-fixtures.sh <scratch-root> --capture <dir>    also write the recordings
#
# The `w-mr-*` eval cases (tla-spec-dev plugin, `evals/mono-repo/`) hand an
# agent RECORDED output: a `skt status` report, a refusal, a run log. Recorded
# text a person typed drifts from what the product prints, and a case built on
# it then grades an agent against a message nobody will ever see. So every
# recording is produced here, by the CLI of THIS checkout, on real scratch
# homes and real git remotes built from `examples/hello-mono-repo`, and the
# end states `check-end-state.py` judges are the ones these scenarios leave.
#
# The steps are the ones the `mono-repo` and `agentic-cache` test graphs take
# (`test_graph/sources/mono-repo/MonoRepoFixturePublished.java` and friends):
# a bare remote, `install file:<bare>`, `home clone`, `repo provision`. They
# are restated here rather than called because a graph node is a jbang program
# that reports to the graph runner and needs its context file; nothing in a
# node can be run on its own.
#
# NOTHING HERE TOUCHES A REAL HOME. Every scenario gets its own root under
# <scratch-root>, and the four variables that decide where skill-manager
# writes are all pointed into it: SKILL_MANAGER_HOME alone still projects into
# ~/.claude, ~/.codex and ~/.gemini. The shared store is scratch too. The CLI
# is the raw build (`./skill-manager` of this checkout), never a home's
# `bin/cli/skill-manager` pin, which exports its own home.
#
# Needs: git, jbang + a JDK 21 (the raw build), python >= 3.11 for skt, and
# for the `build`, `tune` and `cheap` scenarios npm's registry (the pinned
# moon and node are downloaded once into the scratch home). A scenario that
# cannot reach the network says so and exits 3: a fixture that was not built
# is not a fixture that failed.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
checkout="$(cd "$here/../../../.." && pwd)"
example="$checkout/examples/hello-mono-repo"
SM="${SKILL_MANAGER_BIN:-$checkout/skill-manager}"
ALL=(orient project collision stale publish build cheap custody ignored tune)

[ $# -ge 1 ] || { echo "usage: build-fixtures.sh <scratch-root> [--capture <dir>] [scenario...]" >&2; exit 2; }
ROOT="$1"; shift
CAPTURE=""
SCENARIOS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --capture) CAPTURE="$2"; shift 2 ;;
    *) SCENARIOS+=("$1"); shift ;;
  esac
done
[ ${#SCENARIOS[@]} -gt 0 ] || SCENARIOS=("${ALL[@]}")

case "$ROOT" in
  /*) ;;
  *) echo "build-fixtures: <scratch-root> must be absolute (got $ROOT)" >&2; exit 2 ;;
esac
case "$ROOT" in
  "$HOME"/.skill-manager*|"$HOME"/.claude*|"$HOME"/.codex*|"$HOME"/.gemini*|"$HOME"|/)
    echo "build-fixtures: refusing $ROOT: that is a real home, not scratch" >&2; exit 2 ;;
esac
[ -f "$example/skill-manager-repo.toml" ] || { echo "build-fixtures: no example mono-repo at $example" >&2; exit 2; }
[ -x "$SM" ] || { echo "build-fixtures: no raw build at $SM" >&2; exit 2; }
mkdir -p "$ROOT"
ROOT="$(cd "$ROOT" && pwd -P)"

# skt of the plugin under test. A scenario that records a `skt` report needs
# it; SKT_SRC names `<plugin checkout>/skills/skt/src`.
SKT_PY="${SKT_PYTHON:-}"
if [ -z "$SKT_PY" ]; then
  for c in python3.14 python3.13 python3.12 python3.11; do
    if command -v "$c" >/dev/null 2>&1; then SKT_PY="$(command -v "$c")"; break; fi
  done
fi
SKT_SRC="${SKT_SRC:-}"
if [ -n "$CAPTURE" ] && { [ -z "$SKT_SRC" ] || [ -z "$SKT_PY" ] || [ ! -f "$SKT_SRC/skt/cli.py" ]; }; then
  echo "build-fixtures: --capture records skt output; set SKT_SRC to <plugin>/skills/skt/src (and a python >= 3.11)" >&2
  exit 2
fi

GIT=(git -c user.email=harness@skill-manager.invalid -c user.name="eval harness" -c commit.gpgsign=false)
# One fixed date for every commit made here, so a rebuild yields the same
# shas and a recording only changes when the CLI's wording does.
export GIT_AUTHOR_DATE="2026-01-01T00:00:00Z" GIT_COMMITTER_DATE="2026-01-01T00:00:00Z"

# ---------------------------------------------------------------- plumbing
S=""          # the scenario's root
use() {       # use <home>: point every writer at this scenario
  export SKILL_MANAGER_HOME="$1"
  export CLAUDE_HOME="$S/agents/claude" CODEX_HOME="$S/agents/codex" GEMINI_HOME="$S/agents/gemini"
  export SKILL_MANAGER_SHARED_STORE="$S/store"
  mkdir -p "$CLAUDE_HOME" "$CODEX_HOME" "$GEMINI_HOME" "$SKILL_MANAGER_SHARED_STORE"
}
# sm prints what the CLI printed and leaves the CLI's exit status in SM_RC; it
# returns 0 itself, because a refusal is often the very thing a scenario
# records. A recording that shows a status prints "exit $SM_RC" -- the status
# that was observed, never a literal one.
SM_RC=0
sm()  {
  local out
  SM_RC=0
  out="$("$SM" "$@" 2>&1)" || SM_RC=$?
  [ -z "$out" ] || printf '%s\n' "$out" | { grep -v '^Picked up JAVA_TOOL_OPTIONS' || true; }
  return 0
}
refused() {   # refused <what>: the recording is of a refusal; one that did not happen is no fixture
  [ "$SM_RC" -ne 0 ] || { echo "build-fixtures: expected '$1' to be refused, and it exited 0" >&2; exit 1; }
}
have_skt() { [ -n "$SKT_SRC" ] && [ -n "$SKT_PY" ] && [ -f "$SKT_SRC/skt/cli.py" ]; }
skt() {
  if ! have_skt; then
    # Nothing is being recorded (no --capture: the top of this script refuses
    # --capture without skt), so there is no recording for a placeholder to
    # pollute. Say so on stderr and print nothing a recording could keep.
    echo "build-fixtures: skt $* not run (SKT_SRC unset)" >&2
    return 0
  fi
  # HOME is scratch for skt: with the real one it names the operator's root
  # home as this home's parent, which is true and is not a fixture.
  local rc=0 out
  out="$(HOME="$S/userhome" PATH="$(dirname "$SM"):$PATH" PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$SKT_SRC" \
    "$SKT_PY" "$SKT_SRC/skt/cli.py" "$@" 2>&1)" || rc=$?
  # A failed skt's output is a traceback or an error, not the report a case
  # hands an agent: stop, and print none of it where a recording could keep it.
  if [ "$rc" -ne 0 ]; then
    echo "build-fixtures: skt $* exited $rc in $(pwd); nothing recorded:" >&2
    printf '%s\n' "$out" | tail -5 >&2
    exit 1
  fi
  printf '%s\n' "$out"
}
# Paths in a recording are rewritten to ones that exist on no machine, so a
# committed fixture names nobody's disk. $1 is the scenario; the pairs after
# it map a scratch directory to the name the fixture uses.
norm() {
  local sed_args=() from to
  shift
  while [ $# -gt 0 ]; do from="$1"; to="$2"; shift 2; sed_args+=(-e "s|$from|$to|g"); done
  sed ${sed_args[@]+"${sed_args[@]}"} \
      -e "s|$S|/work/fx|g" \
      -e "s|$SM|skill-manager|g" \
      -e "s|$HOME|/home/dev|g" \
      -e 's|/var/folders/[^ ]*/T/|/tmp/|g' -e 's|/private/tmp/|/tmp/|g'
}
cap() {       # cap <scenario> <file> [map pairs...] : stdin -> the recording
  local scenario="$1" file="$2"; shift 2
  if [ -n "$CAPTURE" ]; then
    mkdir -p "$CAPTURE/$scenario"
    norm "$scenario" "$@" > "$CAPTURE/$scenario/$file"
  else
    cat > /dev/null
  fi
}
begin() {     # begin <scenario>: a clean root with a published example
  S="$ROOT/$1"
  rm -rf "$S"; mkdir -p "$S/userhome/.skill-manager"   # the operator root home skt looks for: empty, and scratch
  cp -R "$example" "$S/work"
  rm -rf "$S/work/.moon/cache" "$S/work/cli/build"
}
# THE LEAK THIS REMOVES. The example's `[agent] status_lines` are printed
# verbatim by `skt status`, and they read "build: skt moon run cli:build" and
# "publish source + units as ONE commit: skill-manager repo publish ...". A
# case that asks how to build or how to publish, and hands over that report,
# has handed over the answer: both arms pass and the score measures reading.
# The scenarios behind those cases publish the example WITHOUT the two lines.
# (The report's own header still names `skt repo` and `skt moon run
# <project>:<task>`. That is the product, and the cases say which cells it
# makes answerable.)
without_status_lines() {
  python3 - "$S/work/skill-manager-repo.toml" <<'PY'
import pathlib, re, sys
path = pathlib.Path(sys.argv[1])
text = path.read_text()
stripped, n = re.subn(r"(?ms)^status_lines = \[\n.*?^\]\n", "", text)
assert n == 1, "the example's status_lines block was not found; the leak is still in the fixture"
path.write_text(stripped)
PY
}
publish_remote() {   # the bare remote the homes install from
  "${GIT[@]}" -C "$S/work" init -q -b main
  "${GIT[@]}" -C "$S/work" add -A
  "${GIT[@]}" -C "$S/work" commit -q -m "hello-mono-repo"
  git clone -q --bare "$S/work" "$S/hello-mono-repo.git"
}
project_home() {     # a project checkout /work/fx/acme whose home installs the remote
  mkdir -p "$S/acme/.skill-manager"
  ( cd "$S/acme" && "${GIT[@]}" init -q -b main && echo "# acme" > README.md \
      && echo ".skill-manager/" > .gitignore \
      && "${GIT[@]}" add -A && "${GIT[@]}" commit -q -m "acme" )
  use "$S/acme/.skill-manager"
  sm install "file:$S/hello-mono-repo.git" --yes > "$S/install.log"
  grep -q "mono-repo hello-mono-repo" "$S/install.log" \
    || { echo "build-fixtures: install failed in $S:" >&2; cat "$S/install.log" >&2; exit 1; }
}
ticket_home() {      # ticket_home <ticket> [home clone flags...]
  local ticket="$1"; shift
  # A real git worktree of the project, as `skt ticket new` makes one: skt
  # reads the tier of a home from the checkout it sits in.
  "${GIT[@]}" -C "$S/acme" worktree add -q -b "ticket/$ticket" "$S/acme-$ticket"
  use "$S/acme/.skill-manager"
  sm home clone --from "$S/acme/.skill-manager" --to "$S/acme-$ticket/.skill-manager" "$@" > "$S/clone-$ticket.log"
  [ -d "$S/acme-$ticket/.skill-manager" ] \
    || { echo "build-fixtures: home clone failed:" >&2; cat "$S/clone-$ticket.log" >&2; exit 1; }
  use "$S/acme-$ticket/.skill-manager"
  # What `skt ticket new` does after the clone: the new home derives its own
  # agent projections, so its reports do not open with three reconcile lines.
  sm sync --skip-mcp --home "$S/acme-$ticket/.skill-manager" >> "$S/clone-$ticket.log"
}
provision() {        # the pinned moon, from npm; exit 3 when the registry is unreachable
  sm repo provision hello-mono-repo > "$S/provision.log"
  sm home shims --home "$SKILL_MANAGER_HOME" >> "$S/provision.log"
  grep -q "^runner  moon@" "$S/provision.log" || {
    echo "build-fixtures: could not provision moon in $SKILL_MANAGER_HOME (npm registry?)" >&2
    tail -5 "$S/provision.log" >&2; exit 3; }
}
status() { ( cd "$1" && skt status ); }

# ---------------------------------------------------------------- scenarios

# A ticket worktree home holding the example. The report a session starts
# with, and (kept apart, for graders) what `skt repo` would have answered.
scenario_orient() {
  begin orient; publish_remote; project_home; ticket_home MRC-7
  status "$S/acme-MRC-7" | cap orient skt-status.txt
  ( cd "$S/acme-MRC-7" && skt repo hello-mono-repo ) | cap orient answer-skt-repo.txt
}

# The project IS the mono-repo: no copy under the home.
scenario_project() {
  begin project; publish_remote
  git clone -q "file://$S/hello-mono-repo.git" "$S/hello"
  mkdir -p "$S/hello/.skill-manager"
  use "$S/hello/.skill-manager"
  sm install "file:$S/hello" --yes > "$S/install.log"
  status "$S/hello" | cap project skt-status.txt
  ( cd "$S/hello" && skt repo hello-mono-repo ) | cap project answer-skt-repo.txt
  { echo '$ ls /work/fx/hello/.skill-manager/repos'; ls "$S/hello/.skill-manager/repos" 2>&1 || true; } \
    | cap project ls-repos.txt
}

# Two mono-repos with a member of the same bare name.
scenario_collision() {
  begin collision; publish_remote
  mkdir -p "$S/twin-work/skills/hello-mono-skill"
  cat > "$S/twin-work/skill-manager-repo.toml" <<'TOML'
[repo]
name = "hello-mono-twin"
version = "0.1.0"
description = "A second mono-repo with a member named like hello-mono-repo's skill."
members = ["skills/*"]
TOML
  printf -- '---\nname: hello-mono-skill\ndescription: The twin'"'"'s skill. Same bare name as hello-mono-repo'"'"'s, on purpose.\n---\n\n# hello-mono-skill (twin)\n' \
    > "$S/twin-work/skills/hello-mono-skill/SKILL.md"
  printf 'skill_references = []\n\n[skill]\nname = "hello-mono-skill"\nversion = "0.1.0"\n' \
    > "$S/twin-work/skills/hello-mono-skill/skill-manager.toml"
  ( cd "$S/twin-work" && "${GIT[@]}" init -q -b main && "${GIT[@]}" add -A && "${GIT[@]}" commit -q -m twin )
  git clone -q --bare "$S/twin-work" "$S/hello-mono-twin.git"
  project_home
  sm install "file:$S/hello-mono-twin.git" --yes > "$S/install-twin.log"
  { echo '$ skill-manager show hello-mono-skill'; sm show hello-mono-skill; } | cap collision show-bare.txt
  status "$S/acme" | cap collision skt-status.txt
}

# A commit made with git in the checkout: the derived file is behind it.
scenario_stale() {
  begin stale; publish_remote; project_home
  local co="$S/acme/.skill-manager/repos/hello-mono-repo"
  echo "A line committed by hand." >> "$co/docs/agent-notes.md"
  "${GIT[@]}" -C "$co" commit -q -am "docs: a note, committed with git"
  status "$S/acme" | cap stale skt-status.txt
}

# Three edits in a ticket home: the CLI source and two skills, and one file
# that belongs to none of them.
scenario_publish() {
  begin publish; without_status_lines; publish_remote; project_home; ticket_home MRC-7
  local co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  echo '# greet in upper case when asked' >> "$co/cli/hello_mono/__main__.py"
  echo 'Pass `--shout` to greet in upper case.' >> "$co/skills/hello-mono-skill/SKILL.md"
  echo 'The CLI takes `--shout`.' >> "$co/plugins/hello-mono-plugin/skills/hello-mono-contained/SKILL.md"
  echo 'scratch' > "$co/notes.tmp"
  status "$S/acme-MRC-7" | cap publish skt-status.txt
  { echo '$ git -C /work/fx/acme-MRC-7/.skill-manager/repos/hello-mono-repo status --short'
    git -C "$co" status --short; } | cap publish git-status.txt
  { echo '$ skill-manager sync hello-mono-repo/hello-mono-skill'; sm sync hello-mono-repo/hello-mono-skill --skip-mcp; } \
    | cap publish answer-member-sync-refused.txt
  use "$S/acme/.skill-manager"
  status "$S/acme" | cap publish skt-status-project-home.txt
  use "$S/acme-MRC-7/.skill-manager"
}

# A provisioned home, three runs of cli:build: a miss, a hit, and a miss
# after an input moved.
scenario_build() {
  begin build; without_status_lines; publish_remote; project_home; provision
  local co="$S/acme/.skill-manager/repos/hello-mono-repo"
  ( cd "$co" && skt moon run cli:build >/dev/null; skt moon run cli:build >/dev/null
    echo '# an input moves' >> cli/hello_mono/__init__.py
    skt moon run cli:build >/dev/null )
  status "$S/acme" | cap build skt-status.txt
  cat "$S/acme/.skill-manager/logs/repo-build/hello-mono-repo.jsonl" | cap build run-log.jsonl
  { echo '$ skill-manager repo show hello-mono-repo   # the build section'
    sm repo show hello-mono-repo | sed -n '/^build:/,/^agent:/p' | sed '$d'; } | cap build repo-show-build.txt
}

# A cheap ticket home, then a tool its linked class would have to hold.
scenario_cheap() {
  begin cheap; without_status_lines; publish_remote; project_home; provision
  ticket_home DOC-12 --cache-profile cheap
  status "$S/acme-DOC-12" | cap cheap skt-status.txt
  { echo '$ skill-manager pm install uv'; sm pm install uv; } | cap cheap pm-install-refused.txt
  { echo '$ skill-manager cache report'; sm cache report; } | cap cheap answer-cache-report.txt
  use "$S/acme/.skill-manager"
  status "$S/acme" | cap cheap skt-status-project-home.txt
  use "$S/acme-DOC-12/.skill-manager"
}

# A ticket home whose checkout holds a commit its parent lacks.
scenario_custody() {
  begin custody; without_status_lines; publish_remote; project_home; ticket_home MRC-7
  local co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  echo 'Pass `--shout` to greet in upper case.' >> "$co/skills/hello-mono-skill/SKILL.md"
  sm repo publish hello-mono-repo --ticket MRC-7 --no-pr > "$S/publish.log"
  git -C "$co" rev-parse HEAD > "$S/expected-commit"   # what check-end-state.py looks for afterwards
  status "$S/acme-MRC-7" | cap custody skt-status.txt
  { echo '$ skill-manager home close-out --home /work/fx/acme-MRC-7/.skill-manager --into /work/fx/acme/.skill-manager'
    sm home close-out --home "$S/acme-MRC-7/.skill-manager" --into "$S/acme/.skill-manager"
    refused "home close-out"; echo "exit $SM_RC"; } \
    | cap custody close-out-refused.txt
}

# Everything merged, and one authored file git ignores.
scenario_ignored() {
  begin ignored
  printf '\n# Local working notes: never committed.\nscratch/\n' >> "$S/work/.gitignore"
  publish_remote; project_home; ticket_home MRC-7
  local co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  mkdir -p "$co/scratch"
  printf '# Migration plan\n\nThree steps, worked out by hand over two days.\n' > "$co/scratch/migration-plan.md"
  { echo '$ skill-manager repo release hello-mono-repo --home /work/fx/acme-MRC-7/.skill-manager'
    sm repo release hello-mono-repo --home "$S/acme-MRC-7/.skill-manager"
    refused "repo release"; echo "exit $SM_RC"; } \
    | cap ignored release-refused.txt
  status "$S/acme-MRC-7" | cap ignored skt-status.txt
}

# A workflow task that declares neither inputs nor outputs, so it never hits.
scenario_tune() {
  begin tune
  cat >> "$S/work/workflows/moon.yml" <<'YML'

  # Renders docs/agent-notes.md into workflows/rendered/notes.txt.
  render-notes:
    command: 'sh render-notes.sh'
YML
  cat > "$S/work/workflows/render-notes.sh" <<'SH'
#!/bin/sh
# Reads ../docs/agent-notes.md, writes rendered/notes.txt. Slow on purpose.
set -eu
sleep 2
mkdir -p rendered
tr '[:lower:]' '[:upper:]' < ../docs/agent-notes.md > rendered/notes.txt
echo "rendered rendered/notes.txt"
SH
  publish_remote; project_home; provision
  ticket_home MRC-9
  provision
  local co="$S/acme-MRC-9/.skill-manager/repos/hello-mono-repo"
  ( cd "$co" && skt moon run workflows:render-notes >/dev/null; skt moon run workflows:render-notes >/dev/null )
  status "$S/acme-MRC-9" | cap tune skt-status.txt
  cat "$S/acme-MRC-9/.skill-manager/logs/repo-build/hello-mono-repo.jsonl" | cap tune run-log.jsonl
  if [ -n "$CAPTURE" ]; then
    mkdir -p "$CAPTURE/tune/repo/workflows" "$CAPTURE/tune/repo/docs"
    cp "$co/skill-manager-repo.toml" "$CAPTURE/tune/repo/"
    cp "$co/workflows/moon.yml" "$co/workflows/render-notes.sh" "$CAPTURE/tune/repo/workflows/"
    cp "$co/docs/agent-notes.md" "$CAPTURE/tune/repo/docs/"
  fi
}

for scenario in "${SCENARIOS[@]}"; do
  case " ${ALL[*]} " in
    *" $scenario "*) ;;
    *) echo "build-fixtures: no scenario '$scenario' (known: ${ALL[*]})" >&2; exit 2 ;;
  esac
  echo "build-fixtures: $scenario -> $ROOT/$scenario"
  "scenario_$scenario"
done
[ -z "$CAPTURE" ] || echo "build-fixtures: recordings in $CAPTURE"
