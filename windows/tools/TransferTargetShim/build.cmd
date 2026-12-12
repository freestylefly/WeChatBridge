@echo off
setlocal
cd /d "%~dp0"
call env.cmd
set OUT=obj\bin
if not exist %OUT% mkdir %OUT%
call build-winmd.cmd || exit /b 1
call build-projection.cmd || exit /b 1

set CPPWINRT=C:\Program Files (x86)\Windows Kits\10\Include\%SDKVER%\cppwinrt
set FLAGS=/nologo /utf-8 /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE /I gen /I . /I "%CPPWINRT%" /Fo%OUT%\ /Fp%OUT%\shim.pch

cl %FLAGS% /Yc"pch.h" /c pch.cpp || exit /b 1
for %%f in (module TransferTargetWatcher Discovery InboxHandoff) do (
    cl %FLAGS% /Yu"pch.h" /c %%f.cpp || exit /b 1
)
link /nologo /dll /def:module.def /out:%OUT%\TransferTargetShim.dll %OUT%\pch.obj %OUT%\module.obj %OUT%\TransferTargetWatcher.obj %OUT%\Discovery.obj %OUT%\InboxHandoff.obj windowsapp.lib runtimeobject.lib ole32.lib oleaut32.lib shlwapi.lib uuid.lib shell32.lib advapi32.lib onecore.lib || exit /b 1
copy /y obj\merged\Windows.ApplicationModel.DataTransfer.winmd %OUT%\ >nul
echo built %OUT%\TransferTargetShim.dll

cl /nologo /utf-8 /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE WeiLaunch.cpp /Fo%OUT%\ /Fe%OUT%\WeiLaunch.exe /link advapi32.lib shell32.lib || exit /b 1
echo built %OUT%\WeiLaunch.exe
