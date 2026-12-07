#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, and again (up to three attempts) when Maven Central refuses a dependency
# download with HTTP 429 or 403, which it does under load. Any other failure fails at once.
set -uo pipefail
log=$(mktemp)
for attempt in 1 2 3; do
  ./gradlew "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -eq 3 ] || ! grep -qE "Received status code (429|403) from server" "$log"; then
    exit "$status"
  fi
  echo "::warning::Maven Central refused a download (HTTP 429/403); retrying in $((attempt * 60)) s"
  sleep $((attempt * 60))
done
