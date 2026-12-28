@echo off
rem Locate VC tools via vswhere (works for Community/Pro/Enterprise and CI images).
set VSWHERE=C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe
if not exist "%VSWHERE%" set VSWHERE=C:\Program Files\Microsoft Visual Studio\Installer\vswhere.exe
for /f "usebackq delims=" %%i in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set VSINSTALL=%%i
if not defined VSINSTALL (
    if exist "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" (
        set VSINSTALL=C:\Program Files\Microsoft Visual Studio\2022\Community
    )
)
if not defined VSINSTALL (echo vswhere: MSVC toolset not found & exit /b 1)
call "%VSINSTALL%\VC\Auxiliary\Build\vcvars64.bat" >nul

rem Pick the newest installed Windows SDK that ships midlrt.exe.
set SDKVER=
for /f "delims=" %%v in ('dir /b /ad /o-n "C:\Program Files (x86)\Windows Kits\10\bin\10.*"') do (
    if not defined SDKVER (
        if exist "C:\Program Files (x86)\Windows Kits\10\bin\%%v\x64\midlrt.exe" set SDKVER=%%v
    )
)
if not defined SDKVER (echo no Windows SDK with midlrt found & exit /b 1)
set SDKBIN=C:\Program Files (x86)\Windows Kits\10\bin\%SDKVER%\x64
set UNIONMD=C:\Program Files (x86)\Windows Kits\10\UnionMetadata\%SDKVER%
