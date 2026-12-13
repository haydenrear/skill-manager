set -e
R=$1
export HOME=$R/userhome SKILL_MANAGER_HOME=$R/home CLAUDE_HOME=$R/userhome CODEX_HOME=$R/userhome/.codex GIT_CONFIG_GLOBAL=$R/userhome/gitconfig
git config --global user.email t@t; git config --global user.name t; git config --global init.defaultBranch main
git init -q --bare $R/upstream.git
git clone -q $R/upstream.git $R/seed; cd $R/seed; echo a>a; git add a; git commit -qm a; git push -q origin main
mkdir -p $R/home/units; git clone -q $R/upstream.git $R/home/units/foo
cd $R/seed; echo b>b; git add b; git commit -qm b; git push -q origin main   # C2: store lacks it
cd $R/home/units/foo; echo l>l; git add l; git commit -qm local   # unpushed local commit
