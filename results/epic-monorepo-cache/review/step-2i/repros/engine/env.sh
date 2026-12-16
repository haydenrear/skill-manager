# shared fixture env for the step-2g engine repros: everything under the scratch dir
export S=/private/tmp/claude-501/s/781985507452/scratchpad/review2i-engine
export C=/Users/hayde/IdeaProjects/skill-manager-worktrees/epic-monorepo-cache
export HOME=$S/home XDG_CONFIG_HOME=$S/xdg/config XDG_DATA_HOME=$S/xdg/data XDG_CACHE_HOME=$S/xdg/cache XDG_STATE_HOME=$S/xdg/state
mkdir -p $HOME
printf '[user]\n\temail = t@t\n\tname = t\n[init]\n\tdefaultBranch = main\n[advice]\n\tdetachedHead = false\n[protocol "file"]\n\tallow = always\n' > $S/gitconfig
export GIT_CONFIG_GLOBAL=$S/gitconfig GIT_CONFIG_NOSYSTEM=1
unset SKILL_MANAGER_HOME CLAUDE_HOME CODEX_HOME GIT_DIR GIT_WORK_TREE
export UV_CACHE_DIR=/Users/hayde/.cache/uv
wta() { uv run -q --project $C/wta wta "$@"; }
jf() { python3 -c 'import json,sys;d=json.load(sys.stdin);print(eval(sys.argv[1]))' "$1"; }
# world in $1: upstream + bare remote
mkworld() {
  case "$1" in $S/*) ;; *) echo "refusing world outside scratch: $1"; exit 2;; esac
  chmod -R u+rwx "$1" 2>/dev/null; rm -rf "$1"; mkdir -p "$1"
  git init -q -b main "$1/up" && echo a > "$1/up/a" && git -C "$1/up" add a && git -C "$1/up" commit -q -m A
  git clone -q --bare "$1/up" "$1/remote.git"
}
# announce then act; prints outcome+cases of the act
announce_act() {
  ANN=$(wta "$@"); printf "%s\n" "$ANN" | jf '(d["outcome"],[ (c["id"],c.get("subject")) for c in d["cases"]])'
  printf "%s\n" "$ANN" | jf 'd["result"].get("text","")' | grep -E '^  (worktree|branch|record|directory|kept|store|note)'
  D=$(printf "%s\n" "$ANN" | jf 'd["result"].get("plan")')
  [ "$D" = None ] && return 0
  wta "$@" --yes --plan $D | jf '(d["outcome"],[(c["id"],c.get("subject"),c.get("detail","")[:160]) for c in d["cases"]])'
}
# wta with a hook between the act's re-walk and its rename (see hook.py)
wta_hooked() { uv run -q --project $C/wta python "$S/repros/hook.py" "$@"; }
wta_step_hooked() { uv run -q --project $C/wta python "$S/repros/hook_step.py" "$@"; }
wta_kill() { uv run -q --project $C/wta python "$S/repros/hook_kill.py" "$@"; }
