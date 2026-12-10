#!/usr/bin/env bash
# Builds the built-in AVR compiler on the host and runs each sketch in a tiny AVR simulator.
# Usage: tools/avrcc-selftest/run.sh   (needs g++ and python3)
set -e
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
g++ -std=c++20 -O1 -o "$tmp/avrcc" "$here/../../app/src/main/cpp/ardroid_avrcc_main.cpp"
for f in arith m printf; do
  "$tmp/avrcc" -mmcu=atmega328p "$here/$f.ino" -o "$tmp/$f.hex" >/dev/null
  python3 "$here/avrsim.py" "$tmp/$f.hex" 400000 | tr -d '\r' > "$tmp/$f.out"
  diff -u "$here/$f.expected" "$tmp/$f.out" && echo "PASS $f"
done
