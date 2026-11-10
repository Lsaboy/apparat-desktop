@echo off
rem Apparat "Send to" entry, from packaging\file-manager\actions. Results go to an Apparat folder
rem next to the first file.
setlocal
set "cli=%LOCALAPPDATA%\Apparat\apparat-cli.exe"
if not exist "%cli%" set "cli=%ProgramFiles%\Apparat\apparat-cli.exe"
"%cli%" --batch convert-image --format jpeg --out "%~dp1Apparat" %*
if errorlevel 1 (pause) else (timeout /t 5 >nul)
