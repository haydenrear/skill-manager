# usage: . co.sh <name>  -- scratch env + project repo $REPO (origin $R/origin.git) on main, ticket worktree $WT on ticket/x,
# both with a home (.skill-manager excluded), a fake skill-manager on PATH ($SMSTATE), real wta (SKT_WTA).
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients
. $S/lib/env.sh $S/run/$1
unset SKILL_MANAGER_HOME SKT_ROOT_HOME
export SKT_WTA=$S/sm/wta SMSTATE=$R/smstate; mkdir -p $SMSTATE
export PATH=$S/lib/smbin:$S/lib/bin:$PATH
REPO=$R/repo; WT=$R/wt
git init -q --bare $R/origin.git
( mkdir -p $REPO && cd $REPO && git init -q -b main && echo a > a && git add a && git commit -qm a \
  && git remote add origin $R/origin.git && git push -q origin main \
  && git worktree add -q -b ticket/x $WT && cd $WT && git push -q -u origin ticket/x ) >/dev/null 2>&1
printf '.skill-manager/\n' >> $REPO/.git/info/exclude
for h in $WT/.skill-manager $REPO/.skill-manager; do mkdir -p $h/installed $h/skills; done
WT=$(cd $WT && pwd -P); REPO=$(cd $REPO && pwd -P)
SK() { (cd "${CWD:-$WT}" && PYTHONPATH=$S/plugin/skills/skt/src $PY -c 'import sys; from skt.cli import main; sys.exit(main())' "$@"); }
# co_new [draft-json-fields]: closeout new in $WT, merge fields into draft; sets $ID
co_new() { ID=$(SK ticket closeout new --ticket x | awk 'NR==1{print $1}'); local d=$(cd $WT && git rev-parse --path-format=absolute --git-common-dir)/skt-closeout/$ID
  $PY - "$d/draft.json" "${1:-{\}}" <<'PY'
import json,sys; p=sys.argv[1]; d=json.load(open(p)); d.update(json.loads(sys.argv[2])); json.dump(d,open(p,'w'))
PY
  ATT=$d; }
co_plan() { SK ticket closeout plan $ID; }
digest() { $PY -c 'import json,sys; print(json.load(open(sys.argv[1]))["digest"])' $ATT/plan.json; }
co_apply() { CWD=$REPO SK ticket closeout apply $ID --accept "${1:-$(digest)}"; }
