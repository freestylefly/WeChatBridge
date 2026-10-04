#Requires -Version 5.1
<#
.SYNOPSIS
  Install the Weixin share-panel compatibility layer on Windows 11 < 26100.

  Standalone distribution — NOT part of the WeChatBridge installer. Run
  elevated; it self-elevates via UAC when needed.

  What it changes (all recorded in %InstallDir%\install-state.json):
    1. Files      -> C:\Program Files\TransferTargetShim\{TransferTargetShim.dll, WeiLaunch.exe}
    2. Metadata   -> C:\Windows\System32\WinMetadata\Windows.ApplicationModel.DataTransfer.*.winmd
    3. Registry   -> HKLM\...\WindowsRuntime\ActivatableClassId\Windows.ApplicationModel.DataTransfer.{...}
    4. IFEO hooks -> HKLM\...\IFEO\{Weixin.exe, shareSender.exe}\Debugger -> WeiLaunch.exe

.PARAMETER Force
  Install even when the OS build is >= 26100 (normally refused — the real API exists).
#>
param(
    [switch]$Force,
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim',
    [string]$WorkDir = 'C:\TTShim'
)
$ErrorActionPreference = 'Stop'

# -- self-elevate --------------------------------------------------------------
$principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $argList = @('-NoProfile','-ExecutionPolicy','Bypass','-File',"`"$PSCommandPath`"") + ($MyInvocation.BoundParameters.GetEnumerator() | ForEach-Object {
        if ($_.Value -is [switch]) { "-$($_.Key)" } else { "-$($_.Key)", "`"$($_.Value)`"" }
    })
    Start-Process powershell.exe -Verb RunAs -ArgumentList $argList -Wait
    exit $LASTEXITCODE
}

$Here = Split-Path -Parent $PSCommandPath
$Shim = Join-Path $Here 'shim.ps1'
$Ns = 'Windows.ApplicationModel.DataTransfer'
$Ifeo = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$Targets = 'Weixin.exe', 'shareSender.exe'

# -- gate ----------------------------------------------------------------------
$build = [int](Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion').CurrentBuild
if ($build -ge 26100 -and -not $Force) {
    throw "OS build $build >= 26100 — the real TransferTargetWatcher exists; compat layer not needed (use -Force to override)."
}

# pre-existing IFEO Debugger on our targets that isn't ours -> abort unless we own it
$state = [ordered]@{ installedAt = (Get-Date).ToString('o'); build = $build; ifeoBackup = @{} }
foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    $existing = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
    if ($existing -and $existing -notlike '*WeiLaunch*') {
        throw "$t already has an IFEO Debugger ('$existing') — refusing to overwrite. Remove it first."
    }
    $state.ifeoBackup[$t] = $existing
}

# -- deploy --------------------------------------------------------------------
foreach ($f in 'TransferTargetShim.dll','WeiLaunch.exe',"$Ns.winmd",'shim.ps1') {
    if (-not (Test-Path (Join-Path $Here $f))) { throw "payload missing: $f (expected next to this script)" }
}

# stop the Weixin plugin that may hold the old DLL
Get-Process shareSender -ErrorAction SilentlyContinue | Stop-Process -Force

# shared work dir: shim logging lives here, must be writable by every user
New-Item -ItemType Directory -Force $WorkDir | Out-Null
& icacls.exe $WorkDir /grant '*S-1-5-32-545:(OI)(CI)M' | Out-Null   # Users: modify

New-Item -ItemType Directory -Force $InstallDir | Out-Null
Copy-Item (Join-Path $Here 'WeiLaunch.exe') $InstallDir -Force

& $Shim -Action backup
& $Shim -Action install-metadata -Stage $Here
& $Shim -Action install-class -Stage $Here -InstallDir $InstallDir

foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    New-Item $k -Force | Out-Null
    New-ItemProperty $k -Name Debugger -Value "`"$InstallDir\WeiLaunch.exe`"" -PropertyType String -Force | Out-Null
}

$state | ConvertTo-Json | Set-Content (Join-Path $InstallDir 'install-state.json') -Encoding UTF8

# -- verify --------------------------------------------------------------------
$ok = $true
foreach ($c in 'TransferTarget','TransferTargetWatcher','TransferTargetDiscoveryOptions') {
    $dll = (Get-ItemProperty "HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\$Ns.$c" -Name DllPath -ErrorAction SilentlyContinue).DllPath
    if ($dll -ne "$InstallDir\TransferTargetShim.dll") { $ok = $false; Write-Warning "class $c registration mismatch: $dll" }
}
foreach ($t in $Targets) {
    $d = (Get-ItemProperty (Join-Path $Ifeo $t) -Name Debugger -ErrorAction SilentlyContinue).Debugger
    if (-not $d) { $ok = $false; Write-Warning "IFEO missing for $t" }
}
if (-not (Test-Path "$env:WINDIR\System32\WinMetadata\$Ns.TransferTargetWatcher.winmd")) { $ok = $false; Write-Warning 'winmd missing' }

Write-Host ''
if ($ok) { Write-Host 'Compat layer installed. Restart Weixin to activate.' -ForegroundColor Green }
else     { Write-Host 'Installed with warnings — check output above.' -ForegroundColor Yellow }
Write-Host "Uninstall: pwsh -File `"$Here\Uninstall-CompatLayer.ps1`""
