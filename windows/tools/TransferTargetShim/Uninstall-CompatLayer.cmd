@echo off
rem Double-clickable entry for users who don't want to touch a terminal.
rem The .ps1 self-elevates via UAC; execution policy is bypassed for this
rem single invocation only — the machine policy is left untouched.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Uninstall-CompatLayer.ps1" %*
pause
