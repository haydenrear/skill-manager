# usage: . fx.sh <name>  -- scratch env (lib/env.sh) + a project repo at $R/proj with a worktree at "$WT"
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2e-clients
. $S/lib/env.sh $S/run/$1
export SKT_WTA=$S/sm/wta
mkproj() { # mkproj <worktree path>
  (cd $R && mkdir -p proj && cd proj && git init -q && echo a>a && git add a && git commit -qm a && git worktree add -q -b feat "$1") >/dev/null 2>&1
}
confirm_of() { grep -A1 '^To delete exactly this set, run:' | tail -1 | sed 's/^  //'; }
export PATH=$S/lib/bin:$PATH
