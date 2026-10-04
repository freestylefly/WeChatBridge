@echo off
setlocal
cd /d "%~dp0"
call env.cmd
if not exist obj mkdir obj
"%SDKBIN%\midlrt.exe" /nologo /winrt /nomidl /h nul /metadata_dir "%UNIONMD%" /reference "%UNIONMD%\Windows.winmd" /winmd obj\TransferTargets.raw.winmd TransferTargets.idl || exit /b 1
if not exist obj\merged mkdir obj\merged
"%SDKBIN%\mdmerge.exe" -metadata_dir "%UNIONMD%" -i obj -o obj\merged -partial -n:3 || exit /b 1
dir obj\merged
