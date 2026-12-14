# shared fixture env: everything under the scratch dir
export S=/private/tmp/claude-501/s/781985507452/scratchpad/review2f-engine
export C=/Users/hayde/IdeaProjects/skill-manager-worktrees/epic-monorepo-cache
export HOME=$S/home XDG_CONFIG_HOME=$S/xdg/config XDG_DATA_HOME=$S/xdg/data XDG_CACHE_HOME=$S/xdg/cache XDG_STATE_HOME=$S/xdg/state
mkdir -p $HOME
printf '[user]\n\temail = t@t\n\tname = t\n[init]\n\tdefaultBranch = main\n[advice]\n\tdetachedHead = false\n[protocol "file"]\n\tallow = always\n' > $S/gitconfig
export GIT_CONFIG_GLOBAL=$S/gitconfig GIT_CONFIG_NOSYSTEM=1
unset SKILL_MANAGER_HOME CLAUDE_HOME CODEX_HOME GIT_DIR GIT_WORK_TREE
export UV_CACHE_DIR=/Users/hayde/.cache/uv
wta() { uv run -q --project $C/wta wta "$@"; }
jf() { python3 -c 'import json,sys;d=json.load(sys.stdin);print(eval(sys.argv[1]))' "$1"; }
# world W in $1: upstream + bare remote; stores under $1/stores
mkworld() {
  rm -rf "$1"; mkdir -p "$1"
  git init -q -b main "$1/up" && echo a > "$1/up/a" && git -C "$1/up" add a && git -C "$1/up" commit -q -m A
  git clone -q --bare "$1/up" "$1/remote.git"
}
