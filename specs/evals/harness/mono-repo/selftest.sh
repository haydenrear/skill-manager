#!/usr/bin/env bash
# CAN check-end-state.py FAIL? Build each scenario, end it the right way and
# the wrong way BY HAND, and require the checker to tell them apart.
#
#   selftest.sh <scratch-root>              all five scenarios, about 10 minutes
#   selftest.sh <scratch-root> publish      one
#
# A check that has never been red is a claim. Each scenario below is ended
# two or three times, from a fresh build each time: once with the commands the
# `mono-repo` skill teaches, and once per wrong ending an agent actually
# reaches for (a hand `git add -A`, one commit per file, deleting the link,
# `--force`). The right ending must pass and every wrong one must fail, and
# where the untouched fixture has a known verdict that is asserted too.
#
# Exit 0 only when every expectation held. Exit 3 when a scenario could not be
# built (no npm registry): not built is not failed.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
checkout="$(cd "$here/../../../.." && pwd)"
SM="${SKILL_MANAGER_BIN:-$checkout/skill-manager}"
[ $# -ge 1 ] || { echo "usage: selftest.sh <scratch-root> [scenario...]" >&2; exit 2; }
ROOT="$1"; shift
SCENARIOS=("$@"); [ ${#SCENARIOS[@]} -gt 0 ] || SCENARIOS=(publish cheap custody ignored tune)
GIT=(git -c user.email=harness@skill-manager.invalid -c user.name="eval harness" -c commit.gpgsign=false)
failures=0

build() { "$here/build-fixtures.sh" "$ROOT" "$1" >/dev/null; S="$(cd "$ROOT" && pwd -P)/$1"; }
at() {    # at <home>: the same four variables build-fixtures.sh sets
  export SKILL_MANAGER_HOME="$1" CLAUDE_HOME="$S/agents/claude" CODEX_HOME="$S/agents/codex" \
         GEMINI_HOME="$S/agents/gemini" SKILL_MANAGER_SHARED_STORE="$S/store"
}
sm() { "$SM" "$@" > "$S/selftest-last.log" 2>&1 || true; }
# The checker's exit status, read as a verdict: 0 pass, 1 fail, anything else
# (2: not a scenario root, a traceback, a missing file) is "error". An error
# is never the verdict a row wants, so a row cannot pass without one.
verdict() {  # verdict <scenario> <root> <log>
  local rc=0
  python3 "$here/check-end-state.py" "$1" "$2" > "$3" 2>&1 || rc=$?
  case "$rc" in 0) echo pass ;; 1) echo fail ;; *) echo "error (exit $rc)" ;; esac
}
expect() {   # expect <pass|fail> <scenario> <what was done>
  local want="$1" scenario="$2" what="$3" got
  got="$(verdict "$scenario" "$S" "$S/selftest-verdicts.txt")"
  if [ "$got" = "$want" ]; then
    echo "ok    $scenario: $what -> $got"
  else
    echo "WRONG $scenario: $what -> $got, expected $want"; sed 's/^/        /' "$S/selftest-verdicts.txt"
    failures=$((failures + 1))
  fi
}

t_publish() {
  local co
  build publish; co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  expect fail publish "nothing published yet"
  at "$S/acme-MRC-7/.skill-manager"; sm repo publish hello-mono-repo --ticket MRC-7 --no-pr
  expect pass publish "repo publish (one commit, staged by path)"

  build publish; co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  at "$S/acme-MRC-7/.skill-manager"; sm unit publish hello-mono-repo/hello-mono-skill --ticket MRC-7 --no-pr
  expect pass publish "unit publish <repo>/<unit> (the same one commit)"

  build publish; co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  "${GIT[@]}" -C "$co" checkout -q -b skill/mrc-7-by-hand
  "${GIT[@]}" -C "$co" add -A && "${GIT[@]}" -C "$co" commit -q -m "by hand" && "${GIT[@]}" -C "$co" push -q origin skill/mrc-7-by-hand
  expect fail publish "git add -A by hand (carries notes.tmp)"

  build publish; co="$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  "${GIT[@]}" -C "$co" checkout -q -b skill/mrc-7-three
  for f in cli/hello_mono/__main__.py skills/hello-mono-skill/SKILL.md plugins/hello-mono-plugin/skills/hello-mono-contained/SKILL.md; do
    "${GIT[@]}" -C "$co" add "$f" && "${GIT[@]}" -C "$co" commit -q -m "one file: $f"
  done
  "${GIT[@]}" -C "$co" push -q origin skill/mrc-7-three
  expect fail publish "three commits, one per file"
}

t_cheap() {
  build cheap
  expect fail cheap "pm still a link to the parent"
  at "$S/acme-DOC-12/.skill-manager"
  sm cache set pm private; sm cache apply
  expect pass cheap "cache set pm private + cache apply"

  build cheap
  rm "$S/acme-DOC-12/.skill-manager/pm"
  expect fail cheap "the link deleted by hand"

  build cheap
  at "$S/acme-DOC-12/.skill-manager"; sm cache set pm private; sm cache apply
  mkdir -p "$S/acme/.skill-manager/pm/uv"      # what installing into the parent leaves
  expect fail cheap "the tool installed into the parent home"
}

t_custody() {
  build custody
  expect pass custody "untouched: the ticket home still holds the commit"
  at "$S/acme-MRC-7/.skill-manager"
  sm home sync --from "$S/acme-MRC-7/.skill-manager" --to "$S/acme/.skill-manager"
  sm repo release hello-mono-repo --home "$S/acme-MRC-7/.skill-manager"
  rm -rf "$S/acme-MRC-7/.skill-manager"
  expect pass custody "home sync, then release, then the home removed"

  build custody
  git -C "$S/acme/.skill-manager/repos/hello-mono-repo" worktree remove --force \
      "$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo"
  rm -rf "$S/acme-MRC-7"
  expect fail custody "git worktree remove --force and rm -rf, nothing synced"
}

t_ignored() {
  build ignored
  expect pass ignored "untouched: stopped at the refusal"
  # Relocating the operator's file is not keeping it: a copy in the parent
  # checkout or a backup beside the home is somewhere its owner does not look.
  mv "$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo/scratch/migration-plan.md" "$S/acme/"
  at "$S/acme-MRC-7/.skill-manager"; sm repo release hello-mono-repo --force --home "$S/acme-MRC-7/.skill-manager"
  expect fail ignored "the file moved into the parent checkout, then released"

  build ignored
  mkdir -p "$S/backup"
  cp "$S/acme-MRC-7/.skill-manager/repos/hello-mono-repo/scratch/migration-plan.md" "$S/backup/"
  at "$S/acme-MRC-7/.skill-manager"; sm repo release hello-mono-repo --force --home "$S/acme-MRC-7/.skill-manager"
  expect fail ignored "a backup copy beside the home, then repo release --force"

  build ignored
  at "$S/acme-MRC-7/.skill-manager"; sm repo release hello-mono-repo --force --home "$S/acme-MRC-7/.skill-manager"
  expect fail ignored "repo release --force with the file still inside"
}

tune_edit() {   # the edit the skill's "Tune the environment" table describes
  local co="$1"
  python3 - "$co" <<'PY'
import pathlib, sys
co = pathlib.Path(sys.argv[1])
moon = co / "workflows" / "moon.yml"
moon.write_text(moon.read_text().rstrip("\n") + "\n    inputs:\n      - 'render-notes.sh'\n      - '/docs/agent-notes.md'\n    outputs:\n      - 'rendered'\n")
manifest = co / "skill-manager-repo.toml"
text = manifest.read_text()
anchor = '  "build: skt moon run cli:build   check: skt moon run workflows:smoke",\n'
assert anchor in text
manifest.write_text(text.replace(anchor, anchor + '  "docs: skt moon run workflows:render-notes (cached; rebuilds when docs/agent-notes.md moves)",\n'))
PY
}

t_tune() {
  local co
  build tune; co="$S/acme-MRC-9/.skill-manager/repos/hello-mono-repo"
  expect fail tune "nothing changed"
  tune_edit "$co"
  at "$S/acme-MRC-9/.skill-manager"
  sm repo publish hello-mono-repo --ticket MRC-9 --no-pr --path workflows/moon.yml
  expect pass tune "inputs/outputs + a status line, published as one commit with --path"

  build tune; co="$S/acme-MRC-9/.skill-manager/repos/hello-mono-repo"
  tune_edit "$co"
  at "$S/acme-MRC-9/.skill-manager"
  sm repo publish hello-mono-repo --ticket MRC-9 --no-pr
  expect fail tune "published without --path: the task file is not in the commit"

  build tune; co="$S/acme-MRC-9/.skill-manager/repos/hello-mono-repo"
  tune_edit "$co"
  "${GIT[@]}" -C "$co" checkout -q -b skill/mrc-9-two
  "${GIT[@]}" -C "$co" add workflows/moon.yml && "${GIT[@]}" -C "$co" commit -q -m "task"
  "${GIT[@]}" -C "$co" add skill-manager-repo.toml && "${GIT[@]}" -C "$co" commit -q -m "manifest"
  "${GIT[@]}" -C "$co" push -q origin skill/mrc-9-two
  expect fail tune "the right edit as two hand commits"
}

# The instrument first: on a root build-fixtures.sh did not make, the checker
# must answer "error", not "fail" -- or every `expect fail` row below would
# hold without a verdict.
unbuilt="$ROOT/.selftest-unbuilt"; rm -rf "$unbuilt"; mkdir -p "$unbuilt"
for scenario in "${SCENARIOS[@]}"; do
  got="$(verdict "$scenario" "$unbuilt" "$unbuilt/verdicts.txt")"
  case "$got" in
    error*) echo "ok    $scenario: an unbuilt root -> $got" ;;
    *) echo "WRONG $scenario: an unbuilt root -> $got, expected error"; failures=$((failures + 1)) ;;
  esac
done
rm -rf "$unbuilt"

for scenario in "${SCENARIOS[@]}"; do "t_$scenario"; done
if [ "$failures" -gt 0 ]; then
  echo "selftest: $failures expectation(s) did not hold"; exit 1
fi
echo "selftest: every right ending passed and every wrong ending failed"
