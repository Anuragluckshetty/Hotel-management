#!/usr/bin/env bash
# Compile and start the Hotel Management System (needs JDK 17+).
set -e
cd "$(dirname "$0")"
mkdir -p out
javac -d out -cp "lib/*" src/hotel/*.java
echo "Starting server..."
java -cp "out:lib/*" hotel.Server
