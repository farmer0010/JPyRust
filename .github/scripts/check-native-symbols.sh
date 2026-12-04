#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
java="$root/java-api/src/main/java/com/jpyrust/JPyRustBridge.java"
natives="$root/java-api/src/main/resources/natives"
libs=("$natives/darwin-aarch64/jpyrust.dylib" "$natives/linux-x86_64/jpyrust.so" "$natives/windows-x86_64/jpyrust.dll")

methods=$( (grep -oE '\bnative\s+[][A-Za-z0-9_<>]+\s+[A-Za-z0-9_]+\s*\(' "$java" | sed -E 's/.*\s([A-Za-z0-9_]+)\s*\($/\1/' | sort -u) || true)
[[ -n "$methods" ]] || { echo "no native methods found in $java"; exit 1; }

missing=0
for lib in "${libs[@]}"; do
  [[ -f "$lib" ]] || { echo "missing ${lib#$root/}"; missing=1; continue; }
  for m in $methods; do
    symbol="Java_com_jpyrust_JPyRustBridge_$m"
    if [[ "$(LC_ALL=C grep -a -c "$symbol" "$lib" || true)" == 0 ]]; then
      echo "${lib#$root/}: $symbol not found"
      missing=1
    fi
  done
done

if [[ $missing != 0 ]]; then
  echo "Committed natives are older than JPyRustBridge.java. Run: gh workflow run refresh-natives.yml"
  exit 1
fi
echo "Committed natives export all $(echo "$methods" | wc -l | tr -d ' ') native methods: $(echo $methods)"
