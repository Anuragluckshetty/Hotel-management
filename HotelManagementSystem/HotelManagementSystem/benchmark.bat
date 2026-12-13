@echo off
cd /d "%~dp0"
if not exist out mkdir out
javac -d out -cp "lib/*" src/hotel/*.java || exit /b 1
java -cp "out;lib/*" hotel.Benchmark
