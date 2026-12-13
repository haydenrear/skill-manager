export S=/private/tmp/claude-501/s/781985507452/scratchpad/review2b-engine
export HOME=$S/home; mkdir -p $HOME
unset SKILL_MANAGER_HOME CLAUDE_HOME CODEX_HOME
export GIT_CONFIG_NOSYSTEM=1 GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
wta() { uv run -q --project $S/wta wta "$@"; }
mkupstream() { rm -rf $1; git init -q -b main $1 && git -C $1 commit -q --allow-empty -m init && git -C $1 config receive.denyCurrentBranch ignore; }
