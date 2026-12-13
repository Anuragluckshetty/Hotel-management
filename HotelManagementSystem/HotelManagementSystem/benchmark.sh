#!/usr/bin/env bash
# Measures the availability search before and after the SQL optimisations.
set -e
cd "$(dirname "$0")"
mkdir -p out
javac -d out -cp "lib/*" src/hotel/*.java
java -cp "out:lib/*" hotel.Benchmark
