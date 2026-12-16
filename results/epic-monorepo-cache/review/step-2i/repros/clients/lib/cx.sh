# usage: . cx.sh <name> -- scratch HOME/git config at $X, J() runs the CodexPluginCopy probe
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients
X=$S/run/$1; rm -rf "$X"; mkdir -p "$X/home"; cd "$X"
export HOME=$X/home GIT_CONFIG_GLOBAL=$X/home/gitconfig GIT_CONFIG_NOSYSTEM=1 CODEX_HOME=$X/codexhome XDG_CONFIG_HOME=$X/xdg JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
git config --global user.email t@t; git config --global user.name t; git config --global init.defaultBranch main
J() { jbang $S/lib/jcodex/JCodex.java "$@" 2>/dev/null; }
# fakeadd <source> <dest>: codex-cli 0.177.4's `plugin add` as measured (MRC-59 codex-copy.txt): a copy, .git included, symlinks dropped
fakeadd() { rm -rf "$2"; mkdir -p "$(dirname "$2")"; cp -R "$1" "$2"; find "$2" -type l -delete; }
