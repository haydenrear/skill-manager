export S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-engine
export HOME=$S/home XDG_CONFIG_HOME=$S/xdg/config XDG_DATA_HOME=$S/xdg/data XDG_CACHE_HOME=$S/xdg/cache XDG_STATE_HOME=$S/xdg/state
mkdir -p $HOME; : > $S/gitconfig; export GIT_CONFIG_GLOBAL=$S/gitconfig
unset SKILL_MANAGER_HOME CLAUDE_HOME CODEX_HOME
export UV_CACHE_DIR=/Users/hayde/.cache/uv
export GIT_CONFIG_NOSYSTEM=1 GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
wta() { uv run -q --project $S/wta wta "$@"; }
j() { python3 -c 'import json,sys;d=json.load(sys.stdin);print(d["outcome"],d.get("exit_code"),[c["id"] for c in d.get("cases",[])],json.dumps(d.get("result"))[:400])'; }
mkupstream() { rm -rf $1; git init -q -b main $1 && git -C $1 commit -q --allow-empty -m init && git -C $1 config receive.denyCurrentBranch ignore; }
wtaf() { uv run -q --project $S/wta python $S/repros/failonce.py "$@"; }
