. /private/tmp/claude-501/s/781985507452/scratchpad/review2f-engine/repros/env.sh
for entry in store checkout; do for k in 0; do
W=$S/w-g5r-$entry-$k; mkworld $W; ST=$W/stores/s.git
for h in A B; do wta add --store $ST --url $W/remote.git --home-id $h --path $W/homes/$h/repo --home $W/homes/$h >/dev/null; done
git --git-dir=$ST update-ref refs/heads/home/A/side refs/heads/home/A/main
if [ $entry = store ]; then ARGV=(release --store $ST --home-id A); else ARGV=(release --checkout $W/homes/A/repo); fi
D=$(wta "${ARGV[@]}" | jf 'd["result"]["plan"]')
WTA_TEST_KILL_AFTER_RENAME=$k uv run -q --project $C/wta wta "${ARGV[@]}" --yes --plan $D >/dev/null; ec=$?
OUT=$(wta "${ARGV[@]}"); o=$(printf '%s' "$OUT" | jf 'd["outcome"]')
if [ "$o" = announced ]; then wta "${ARGV[@]}" --yes --plan $(printf '%s' "$OUT" | jf 'd["result"]["plan"]') >/dev/null; fi
LEFT="$(ls -a $W/homes/A | grep wta-deleting) $(git --git-dir=$ST for-each-ref --format='%(refname)' refs/heads/home/A) $(ls $ST/wta/homes/A.json 2>/dev/null) $(ls -d $W/homes/A/repo 2>/dev/null) $(git --git-dir=$ST worktree list | grep -c homes/A)"
echo "$entry kill@$k exit=$ec rerun=$o left=[$LEFT]"
done; done
