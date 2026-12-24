@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0kiosk-setup.ps1" %*
pause
