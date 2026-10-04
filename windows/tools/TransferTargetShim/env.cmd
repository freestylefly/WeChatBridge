@echo off
call "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" >nul
set SDKVER=10.0.26100.0
set SDKBIN=C:\Program Files (x86)\Windows Kits\10\bin\%SDKVER%\x64
set UNIONMD=C:\Program Files (x86)\Windows Kits\10\UnionMetadata\%SDKVER%
