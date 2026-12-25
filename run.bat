@echo off
cd /d "%~dp0"
javac -d out src\*.java
if errorlevel 1 goto end
java -cp "out;lib/*" Start
:end
pause
