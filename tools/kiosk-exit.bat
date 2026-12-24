@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0kiosk-exit.ps1" %*
pause
