@echo off
rem Adds the "Send to > Apparat - ..." entries to Explorer for this Windows user, or removes them
rem with: install-sendto.cmd /uninstall
setlocal
set "sendto=%APPDATA%\Microsoft\Windows\SendTo"
if /i "%~1"=="/uninstall" (
    del /q "%sendto%\Apparat - *.cmd" 2>nul
    echo Apparat "Send to" entries removed.
    exit /b 0
)
copy /y "%~dp0Apparat - *.cmd" "%sendto%\" >nul || exit /b 1
echo Added. Right-click files, then Send to ^> Apparat - ...
