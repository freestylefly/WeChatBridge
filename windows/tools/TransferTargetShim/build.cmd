@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"

rem Usage: build.cmd [version] [outDir]
rem Example: build.cmd 1.1.17.0 ..\..\artifacts\build\WeChatBridge-1.1.17\compat
set "VERSION=%~1"
if "%VERSION%"=="" if defined TTSHIM_VERSION set "VERSION=%TTSHIM_VERSION%"
if "%VERSION%"=="" set "VERSION=1.0.9.0"

set "OUT=%~2"
if "%OUT%"=="" if defined TTSHIM_OUT set "OUT=%TTSHIM_OUT%"
if "%OUT%"=="" set "OUT=obj\bin"

rem Parse version into 4 numeric components (pad missing parts with 0)
set "V1=1"
set "V2=0"
set "V3=9"
set "V4=0"
for /f "tokens=1-4 delims=." %%a in ("%VERSION%") do (
    if not "%%a"=="" set "V1=%%a"
    if not "%%b"=="" set "V2=%%b"
    if not "%%c"=="" set "V3=%%c"
    if not "%%d"=="" set "V4=%%d"
)
set "FULL_VERSION=!V1!.!V2!.!V3!.!V4!"

call env.cmd || exit /b 1
set "OBJ=obj\build"
if not exist "%OBJ%" mkdir "%OBJ%"
if not exist "%OUT%" mkdir "%OUT%"

call build-winmd.cmd || exit /b 1
call build-projection.cmd || exit /b 1

set "CPPWINRT=C:\Program Files (x86)\Windows Kits\10\Include\%SDKVER%\cppwinrt"
set "FLAGS=/nologo /utf-8 /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE /I gen /I . /I "%CPPWINRT%" /Fo"%OBJ%\\" /Fp"%OBJ%\shim.pch""

echo [build] TransferTargetShim Version=!FULL_VERSION! SDK=%SDKVER% Out="%OUT%"

rc /nologo /c 65001 /DWB_VER_MAJOR=!V1! /DWB_VER_MINOR=!V2! /DWB_VER_BUILD=!V3! /DWB_VER_REV=!V4! /DWB_VER_STR=\"!FULL_VERSION!\" /fo "%OBJ%\TransferTargetShim.res" TransferTargetShim.rc || exit /b 1
rc /nologo /c 65001 /DWB_VER_MAJOR=!V1! /DWB_VER_MINOR=!V2! /DWB_VER_BUILD=!V3! /DWB_VER_REV=!V4! /DWB_VER_STR=\"!FULL_VERSION!\" /fo "%OBJ%\WeiLaunch.res" WeiLaunch.rc || exit /b 1

cl %FLAGS% /Yc"pch.h" /c pch.cpp || exit /b 1
for %%f in (module TransferTargetWatcher Discovery InboxHandoff) do (
    cl %FLAGS% /Yu"pch.h" /c %%f.cpp || exit /b 1
)
link /nologo /dll /OPT:REF /OPT:ICF /def:module.def /out:"%OUT%\TransferTargetShim.dll" "%OBJ%\pch.obj" "%OBJ%\module.obj" "%OBJ%\TransferTargetWatcher.obj" "%OBJ%\Discovery.obj" "%OBJ%\InboxHandoff.obj" "%OBJ%\TransferTargetShim.res" windowsapp.lib runtimeobject.lib ole32.lib oleaut32.lib shlwapi.lib uuid.lib shell32.lib advapi32.lib onecore.lib || exit /b 1
copy /y obj\merged\Windows.ApplicationModel.DataTransfer.winmd "%OUT%\" >nul || exit /b 1
echo built "%OUT%\TransferTargetShim.dll"

cl /nologo /utf-8 /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE /c WeiLaunch.cpp /Fo"%OBJ%\WeiLaunch.obj" || exit /b 1
link /nologo /SUBSYSTEM:WINDOWS /OPT:REF /OPT:ICF /out:"%OUT%\WeiLaunch.exe" "%OBJ%\WeiLaunch.obj" "%OBJ%\WeiLaunch.res" advapi32.lib shell32.lib kernel32.lib || exit /b 1
echo built "%OUT%\WeiLaunch.exe"
exit /b 0
