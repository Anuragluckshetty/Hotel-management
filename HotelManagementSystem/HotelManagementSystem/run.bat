@echo off
REM Compile and start the Hotel Management System (needs JDK 17+).
cd /d "%~dp0"
if not exist out mkdir out
javac -d out -cp "lib/*" src/hotel/*.java || exit /b 1
echo Starting server...
java -cp "out;lib/*" hotel.Server
