#!/usr/bin/env bash
# Resolve the JBang //DEPS a test-graph job needs BEFORE the graph runs, and
# retry with backoff while Maven Central throttles this runner.
#
# Why (#461): run 46282232974's `test-graph: project-libs` failed at
# `:validationPlanGraph` -- "describe failed for EnvPrepared.java (exit=1)".
# The job's own reachability probe had just recorded Maven Central answering
# HTTP 429 to that runner (and 200 to the 26 other graph jobs, all green), and
# `~/.m2/repository` was absent because nothing cached it. jbang's resolver
# retries a 429 for a few seconds and gives up, so the first node to compile
# (EnvPrepared, pulling in the SDK's otel/jackson deps) died before any node
# ran. Smoke, plugin-smoke, cli-pin and project-resolve failed the same way on
# earlier nights, each with a 429 in its probe. Which graph turns red is just
# which runner drew the throttled egress IP.
#
# A 429 leaves no `.lastUpdated` poisoning (checked locally against a
# throttling mirror), so waiting and resolving again is sound. This only
# FETCHES: the graph, its describe step and every node's assertions run
# unchanged afterwards. If Central still refuses after the last attempt, the
# step fails with that named cause rather than a bare describe exit code.
#
# Usage: jbang-prefetch.sh <entry.java>...
# Env:   PREFETCH_ATTEMPTS (default 5), PREFETCH_DELAY (first wait, seconds,
#        default 20; doubles per attempt: 20+40+80+160 = 5 min worst case).
set -uo pipefail

attempts="${PREFETCH_ATTEMPTS:-5}"
delay="${PREFETCH_DELAY:-20}"

[ "$#" -gt 0 ] || { echo "usage: $0 <entry.java>..." >&2; exit 2; }

for entry in "$@"; do
  [ -f "$entry" ] || { echo "::error::jbang-prefetch: no such file $entry"; exit 2; }
  wait_s="$delay"
  for ((i = 1; i <= attempts; i++)); do
    echo "--- jbang build $entry (attempt $i/$attempts) ---"
    if out="$(jbang build "$entry" 2>&1)"; then
      printf '%s\n' "$out" | tail -5
      break
    fi
    printf '%s\n' "$out" | tail -15
    if [ "$i" -eq "$attempts" ]; then
      code="$(curl -sS -o /dev/null -w '%{http_code}' https://repo1.maven.org/maven2/ 2>/dev/null || echo unreachable)"
      echo "::error title=JBang dependencies unresolvable::$entry could not resolve its //DEPS after $attempts attempts; Maven Central currently answers $code to this runner (429 = rate-limited). This is the runner's network, not the graph -- re-run the job."
      exit 1
    fi
    echo "resolution failed; waiting ${wait_s}s before retrying (Maven Central throttling is per runner IP)"
    sleep "$wait_s"
    wait_s=$((wait_s * 2))
  done
done
