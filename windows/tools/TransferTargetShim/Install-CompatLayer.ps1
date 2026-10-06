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
    5. Watchdog   -> scheduled task WeChatBridge-CompatGuard (boot, SYSTEM):
       removes everything once the OS reaches build 26100, and strips dangling
       IFEO hooks if the binaries are ever deleted out from under us

.PARAMETER Force
  Install even when the OS build is >= 26100 (normally refused — the real API exists).
#>
param(
    [switch]$Force,
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim'
)
$ErrorActionPreference = 'Stop'

# -- self-elevate --------------------------------------------------------------
$principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $argList = @('-NoProfile','-ExecutionPolicy','Bypass','-File',"`"$PSCommandPath`"") + ($MyInvocation.BoundParameters.GetEnumerator() | ForEach-Object {
        if ($_.Value -is [switch]) { "-$($_.Key)" } else { "-$($_.Key)", "`"$($_.Value)`"" }
    })
    $p = Start-Process powershell.exe -Verb RunAs -ArgumentList $argList -Wait -PassThru
    exit $p.ExitCode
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
# x64 binaries only. On ARM64 Windows an x64 WeiLaunch could not debug a native
# ARM64 Weixin — installing anyway would break Weixin's launch chain outright.
$osArch = if ($env:PROCESSOR_ARCHITEW6432) { $env:PROCESSOR_ARCHITEW6432 } else { $env:PROCESSOR_ARCHITECTURE }
if ($osArch -ne 'AMD64' -and -not $Force) {
    throw "OS architecture '$osArch' is not supported — compat layer ships x64 binaries only (use -Force to override)."
}

# pre-existing IFEO Debugger on our targets that isn't ours -> abort unless we own it.
# "Ours" = exact match against the two known WeiLaunch locations (the .exe path
# token of the Debugger command line) — never a substring match, so a third-party
# hook whose path happens to contain 'WeiLaunch' is not silently adopted.
# Our own value (reinstall/migration) is NOT backed up — restoring it after
# uninstall would leave a Debugger pointing at a deleted file and brick Weixin.
$ours = @("$InstallDir\WeiLaunch.exe", 'C:\TTShim\WeiLaunch.exe')   # install dir + legacy manual-deploy path
$state = [ordered]@{ installedAt = (Get-Date).ToString('o'); build = $build; ifeoBackup = @{} }
foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    $existing = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
    if ($existing) {
        $exe = if ($existing -match '^"([^"]+)"') { $Matches[1] } elseif ($existing -match '^(\S+)') { $Matches[1] } else { '' }
        if ($ours -notcontains $exe) {
            throw "$t already has an IFEO Debugger ('$existing') — refusing to overwrite. Remove it first."
        }
    }
    $state.ifeoBackup[$t] = $null
}

# -- deploy --------------------------------------------------------------------
foreach ($f in 'TransferTargetShim.dll','WeiLaunch.exe',"$Ns.winmd",'shim.ps1') {
    if (-not (Test-Path (Join-Path $Here $f))) { throw "payload missing: $f (expected next to this script)" }
}

# stop the Weixin plugin that may hold the old DLL
Get-Process shareSender -ErrorAction SilentlyContinue | Stop-Process -Force

# shared work dir: shim logging lives here, must be writable by every user
# (C:\TTShim is hardcoded in TransferTargetShim.dll / WeiLaunch.exe — keep in sync)
New-Item -ItemType Directory -Force 'C:\TTShim' | Out-Null
& icacls.exe 'C:\TTShim' /grant '*S-1-5-32-545:(OI)(CI)M' | Out-Null   # Users: modify

New-Item -ItemType Directory -Force $InstallDir | Out-Null
Copy-Item (Join-Path $Here 'WeiLaunch.exe') $InstallDir -Force
# keep the uninstaller + primitives with the install — the box can then clean
# itself up even after the user deleted the zip (WeChatBridge's cleanup prompt
# points at this copy)
Copy-Item (Join-Path $Here 'Uninstall-CompatLayer.ps1'), (Join-Path $Here 'shim.ps1') $InstallDir -Force

& $Shim -Action backup
& $Shim -Action install-metadata -Stage $Here
& $Shim -Action install-class -Stage $Here -InstallDir $InstallDir

# persist state BEFORE touching IFEO so a mid-install failure never loses the backup
$state | ConvertTo-Json | Set-Content (Join-Path $InstallDir 'install-state.json') -Encoding UTF8

foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    New-Item $k -Force | Out-Null
    New-ItemProperty $k -Name Debugger -Value "`"$InstallDir\WeiLaunch.exe`"" -PropertyType String -Force | Out-Null
}

# watchdog: runs as SYSTEM at every boot. Two duties — self-remove the whole
# layer once the OS grows the real API (build >= 26100), and strip dangling
# IFEO hooks if our binaries were ever deleted without uninstalling first
# (a Debugger pointing at a missing file would brick Weixin's launch chain).
$guard = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$InstallDir\shim.ps1`" -Action guard -InstallDir `"$InstallDir`""
Register-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Action $guard `
    -Trigger (New-ScheduledTaskTrigger -AtStartup) `
    -Principal (New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest) `
    -Description 'WeChatBridge compat-layer watchdog: self-removes on OS >=26100 or when binaries are missing.' `
    -Force | Out-Null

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
if (-not (Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue)) { $ok = $false; Write-Warning 'watchdog task missing' }

Write-Host ''
if ($ok) { Write-Host 'Compat layer installed. Restart Weixin to activate.' -ForegroundColor Green }
else     { Write-Host 'Installed with warnings — check output above.' -ForegroundColor Yellow }
Write-Host "Uninstall: pwsh -File `"$Here\Uninstall-CompatLayer.ps1`""
