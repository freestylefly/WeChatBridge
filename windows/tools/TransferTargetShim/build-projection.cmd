@echo off
setlocal
cd /d "%~dp0"
call env.cmd
if exist gen rmdir /s /q gen
"%SDKBIN%\cppwinrt.exe" -input obj\merged\Windows.ApplicationModel.DataTransfer.winmd -reference "%UNIONMD%\Windows.winmd" -component gen -output gen || exit /b 1
dir /s /b gen | findstr /i "TransferTarget"
