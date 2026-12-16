#!/bin/bash
# G3: a store deleted with an outside user it never names -- a clone that borrows the store's objects
# through `objects/info/alternates` (`git clone --shared/--reference`). The engine's own catalog
# (cases.py:251, WTA-STORE-HAS-DEPENDENTS) counts a home that "borrows its objects
# (objects/info/alternates)" as a dependent, and Java's MonoRepoCustody.alternatesUsers checked it;
# wta's listing reads `users` only from the store's registrations (plan.py:797-805), and
# _others_hold (plan.py:301-308) likewise. `close-out --home A` deletes store T (inside A) and the
# outside clone X, which borrowed T's objects, is left with a HEAD whose commit no longer exists.
# CONTROL=1: X is a plain clone of T (`--no-local`, no alternates) -> X keeps working.
# Exit 1 = X cannot read its own HEAD commit after the act, and X was not named.
set -u; . "$(dirname "$0")/env.sh"
W=$S/w-e10${CONTROL:-}; mkworld $W
A=$W/homes/A; T=$A/cache/t.git; X=$W/elsewhere/x
wta add --store $W/stores/s.git --url $W/remote.git --home-id A --path $A/repo --home $A >/dev/null
wta add --store $T --url $W/remote.git --home-id B --path $W/homes/B/repo >/dev/null
echo b > $W/homes/B/repo/b; git -C $W/homes/B/repo add b; git -C $W/homes/B/repo commit -qm "B's work"
if [ "${CONTROL:-}" = 1 ]; then git clone -q --no-local -b home/B/main $T $X; else git clone -q --shared -b home/B/main $T $X; fi
echo x > $X/x; git -C $X add x; git -C $X commit -qm "X's own work"
ANN=$(wta close-out --home $A); D=$(printf "%s\n" "$ANN" | jf 'd["result"]["plan"]')
printf "%s\n" "$ANN" | jf 'd["result"]["text"]' | grep -E '^    '
NAMED=$(printf "%s\n" "$ANN" | grep -c "$X")
wta close-out --home $A --yes --plan $D | jf '(d["outcome"],[c["id"] for c in d["cases"]])'
if ! git -C $X log --oneline -3 >/dev/null 2>&1 && [ "$NAMED" = 0 ]; then
  echo "BUG: X borrowed T's objects; T was deleted and X is broken, never named:"; git -C $X log --oneline -3 2>&1 | head -2; exit 1; fi
echo ok; exit 0
