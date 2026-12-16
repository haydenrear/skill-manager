# usage: . env.sh <run-dir>   -- scratch HOME/XDG/git, a scratch skill-manager home at $R/home, SKT function
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients
P=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/plugin
R=$1; rm -rf "$R"; mkdir -p "$R/userhome" "$R/home/installed" "$R/xdg/config" "$R/xdg/data" "$R/xdg/cache" "$R/xdg/state"
export HOME=$R/userhome XDG_CONFIG_HOME=$R/xdg/config XDG_DATA_HOME=$R/xdg/data XDG_CACHE_HOME=$R/xdg/cache XDG_STATE_HOME=$R/xdg/state
export GIT_CONFIG_GLOBAL=$R/userhome/gitconfig GIT_CONFIG_NOSYSTEM=1 SKILL_MANAGER_HOME=$R/home SKT_ROOT_HOME=$R/home
export CLAUDE_HOME=$R/userhome CODEX_HOME=$R/userhome/.codex UV_CACHE_DIR=$R/xdg/cache/uv
unset SKILL_MANAGER_CLI SKILL_MANAGER_WTA SKT_STATUS_WTA SKT_STATUS_WTA_BUDGET
git config --global user.email t@t; git config --global user.name t; git config --global init.defaultBranch main
PY=${PY:-/opt/homebrew/bin/python3}; export PATH=/opt/homebrew/bin:$PATH
SKT() { (cd "$R" && PYTHONPATH=$P/skills/skt/src $PY -c 'import sys; from skt.cli import main; sys.exit(main())' "$@"); }
export PYTHONDONTWRITEBYTECODE=1
