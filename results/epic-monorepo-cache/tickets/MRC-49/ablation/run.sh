#!/bin/bash
# one ablation per guarantee: the guarantee's tests must FAIL with its mechanism removed
cd /Users/hayde/IdeaProjects/skill-manager-worktrees/mrc-49/wta
M=/private/tmp/claude-501/s/781985507452/scratchpad/mrc49/mut
for spec in "G1-nocas:g1" "G2-inuse:g2" "G3-others:g3_a_store_is_planned" "G3-addnolock:g3_wta_add_takes" "G4-nolock:g4" "G5-reverse:g5" "G6-inplace:g6"; do
  mut=${spec%%:*}; k=${spec#*:}
  r=$(env -u SKILL_MANAGER_HOME WTA_MUT=$mut PYTHONPATH=$M uv run --project . pytest tests/test_guarantees.py -q -p no:cacheprovider -rf -k "$k" 2>&1 | grep -E "^FAILED|passed|failed" | sed "s/ - .*//")
  echo "$mut (-k $k): $r"
done
