@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"

rem Usage: build.cmd [version] [manifestPath] [outDir]
rem Example: build.cmd 1.1.17.0 ..\..\build\share-target-build.manifest bin\Release\x64
set "VERSION=%~1"
if "%VERSION%"=="" if defined SHARE_TARGET_VERSION set "VERSION=%SHARE_TARGET_VERSION%"
if "%VERSION%"=="" set "VERSION=1.0.0.0"

set "MANIFEST=%~2"
if "%MANIFEST%"=="" if defined SHARE_TARGET_MANIFEST set "MANIFEST=%SHARE_TARGET_MANIFEST%"
if "%MANIFEST%"=="" set "MANIFEST=..\..\share-target.manifest"

set "OUTDIR=%~3"
if "%OUTDIR%"=="" if defined SHARE_TARGET_OUT set "OUTDIR=%SHARE_TARGET_OUT%"
if "%OUTDIR%"=="" set "OUTDIR=bin\Release\x64"

rem Parse version into 4 numeric components (pad missing parts with 0)
set "V1=1"
set "V2=0"
set "V3=0"
set "V4=0"
for /f "tokens=1-4 delims=." %%a in ("%VERSION%") do (
    if not "%%a"=="" set "V1=%%a"
    if not "%%b"=="" set "V2=%%b"
    if not "%%c"=="" set "V3=%%c"
    if not "%%d"=="" set "V4=%%d"
)
set "FULL_VERSION=!V1!.!V2!.!V3!.!V4!"

rem Locate VS2022 / MSVC x64 toolset via vswhere
set "VSWHERE=C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe"
set "VSINSTALL="
if exist "%VSWHERE%" (
    for /f "usebackq delims=" %%i in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VSINSTALL=%%i"
)
if not defined VSINSTALL (
    if exist "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" (
        set "VSINSTALL=C:\Program Files\Microsoft Visual Studio\2022\Community"
    )
)
if not defined VSINSTALL (
    echo [error] vswhere: MSVC x64 toolset not found
    exit /b 1
)
call "%VSINSTALL%\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1

rem Pick newest Windows 10/11 SDK that provides cppwinrt headers
set "SDKVER="
for /f "delims=" %%v in ('dir /b /ad /o-n "C:\Program Files (x86)\Windows Kits\10\Include\10.*" 2^>nul') do (
    if not defined SDKVER (
        if exist "C:\Program Files (x86)\Windows Kits\10\Include\%%v\cppwinrt\winrt\base.h" set "SDKVER=%%v"
    )
)
if not defined SDKVER (
    echo [error] Windows SDK with cppwinrt headers not found
    exit /b 1
)
set "CPPWINRT=C:\Program Files (x86)\Windows Kits\10\Include\%SDKVER%\cppwinrt"

set "OBJDIR=obj\Release\x64"
if not exist "%OBJDIR%" mkdir "%OBJDIR%"
if not exist "%OUTDIR%" mkdir "%OUTDIR%"

set "OUTEXE=%OUTDIR%\WeChatBridge.ShareTarget.exe"

echo [build] Version=!FULL_VERSION! SDK=%SDKVER% Manifest="%MANIFEST%"

rc /nologo /c 65001 /DWB_VER_MAJOR=!V1! /DWB_VER_MINOR=!V2! /DWB_VER_BUILD=!V3! /DWB_VER_REV=!V4! /DWB_VER_STR=\"!FULL_VERSION!\" /fo "%OBJDIR%\WeChatBridge.ShareTarget.res" WeChatBridge.ShareTarget.rc || exit /b 1

cl /nologo /utf-8 /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE /W3 /I"%CPPWINRT%" /c main.cpp /Fo"%OBJDIR%\main.obj" || exit /b 1

link /nologo /SUBSYSTEM:WINDOWS /OPT:REF /OPT:ICF /MANIFEST:NO /OUT:"%OUTEXE%" "%OBJDIR%\main.obj" "%OBJDIR%\WeChatBridge.ShareTarget.res" windowsapp.lib runtimeobject.lib ole32.lib shell32.lib user32.lib advapi32.lib kernel32.lib || exit /b 1

if exist "%MANIFEST%" (
    mt -nologo -manifest "%MANIFEST%" -outputresource:"%OUTEXE%;#1" || exit /b 1
) else (
    echo [error] Manifest not found: "%MANIFEST%"
    exit /b 1
)

echo [build] Built "%OUTEXE%"
exit /b 0
