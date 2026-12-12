#Requires -Version 5.1
<#
.SYNOPSIS
  Install the Weixin share-panel compatibility layer:
    - x64 Windows 11 < 26100   (full layer: IFEO, winmd, classes, watchdog)
    - ARM64 Windows >= 26100   (class registration only — see notes)

  Standalone distribution — NOT part of the WeChatBridge installer. Run
  elevated; it self-elevates via UAC when needed.

  What it changes (all recorded in %InstallDir%\install-state.json):
    1. Files      -> C:\Program Files\TransferTargetShim\{TransferTargetShim.dll, WeiLaunch.exe}
    2. Metadata   -> C:\Windows\System32\WinMetadata\Windows.ApplicationModel.DataTransfer.*.winmd
    3. Registry   -> HKLM\...\WindowsRuntime\ActivatableClassId\Windows.ApplicationModel.DataTransfer.{...}
    4. IFEO hooks -> HKLM\...\IFEO\{Weixin.exe, shareSender.exe}\Debugger -> WeiLaunch.exe  (x64 only)
    5. Watchdog   -> scheduled task WeChatBridge-CompatGuard (boot, SYSTEM):
       x64   -> removes everything once the OS reaches build 26100, and strips
                dangling IFEO hooks if the binaries are ever deleted
       ARM64 -> rewrites the class registrations if Windows Update reverts them

  ARM64 mode notes: WeChat ships x64-only, and on ARM64 Windows the in-box
  TransferTargets.dll is pure ARM64 — x64 WeChat under emulation gets
  ERROR_BAD_EXE_FORMAT (0x800700C1) on activation. Only the WinRT class
  registration is repointed at the x64 shim; IFEO, PEB spoofing and winmd
  staging are unnecessary because the OS already satisfies WeChat's build
  check and ships the metadata natively. Downside: native ARM64 callers of
  the API cannot load the x64 shim — no such caller is known today.

.PARAMETER Force
  On x64: install even when the OS build is >= 26100 (normally refused).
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
$cv = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
$build = [int]$cv.CurrentBuild
$ubr = if ($null -ne $cv.UBR) { [int]$cv.UBR } else { 0 }
$nativeDllPath = Join-Path $env:WINDIR 'System32\TransferTargets.dll'
$hasNativeDll = Test-Path -LiteralPath $nativeDllPath
# TransferTargetWatcher arrived in Windows 11 24H2 KB5067036 (26100.7015+).
# Early 24H2 builds (26100.1 ~ 26100.7014) lack TransferTargets.dll and DO need
# the compat layer on x64 until updated.
$osHasNativeApi = ($build -gt 26100 -or ($build -eq 26100 -and $ubr -ge 7015)) -and $hasNativeDll
# Detect the real CPU — PROCESSOR_ARCHITEW6432 is only set for 32-bit WOW
# processes; under x64 PowerShell on ARM64 Windows it is empty, so ask WMI.
$cpuArch = (Get-CimInstance Win32_Processor | Select-Object -First 1).Architecture   # 9=x64, 12=ARM64
$isArm64 = ($cpuArch -eq 12)
$mode = if ($isArm64) { 'arm64' } else { 'x64' }
if ($isArm64) {
    # ARM64 needs the build check in WeChat to pass on its own — below 26100
    # WeChat never calls the API, so the shim would never be loaded.
    if ($build -lt 26100) { throw "ARM64 + OS build $build < 26100 is unsupported — WeChat gates on the OS build before calling the API. Upgrade to Windows 11 24H2+ or use the Windows Share sheet." }
}
elseif ($osHasNativeApi -and -not $Force) {
    throw "OS build $build.$ubr already provides native TransferTargets.dll — compat layer not needed (use -Force to override)."
}

# pre-existing IFEO Debugger on our targets that isn't ours -> abort unless we own it.
# "Ours" = exact match against the two known WeiLaunch locations (the .exe path
# token of the Debugger command line) — never a substring match, so a third-party
# hook whose path happens to contain 'WeiLaunch' is not silently adopted.
# Our own value (reinstall/migration) is NOT backed up — restoring it after
# uninstall would leave a Debugger pointing at a deleted file and brick Weixin.
# ARM64 mode never writes IFEO at all.
$ours = @("$InstallDir\WeiLaunch.exe", 'C:\TTShim\WeiLaunch.exe')   # install dir + legacy manual-deploy path
$state = [ordered]@{ installedAt = (Get-Date).ToString('o'); build = $build; ubr = $ubr; mode = $mode; ifeoBackup = @{} }
if (-not $isArm64) {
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
}

# -- deploy --------------------------------------------------------------------
$payload = @('TransferTargetShim.dll','shim.ps1')
if (-not $isArm64) { $payload += 'WeiLaunch.exe', "$Ns.winmd" }   # ARM64 mode: no launcher, no metadata
foreach ($f in $payload) {
    if (-not (Test-Path (Join-Path $Here $f))) { throw "payload missing: $f (expected next to this script)" }
}

# stop the Weixin plugin that may hold the old DLL
Get-Process shareSender -ErrorAction SilentlyContinue | Stop-Process -Force

# shared work dir: shim logging lives here, must be writable by every user
# (C:\TTShim is hardcoded in TransferTargetShim.dll / WeiLaunch.exe — keep in sync)
New-Item -ItemType Directory -Force 'C:\TTShim' | Out-Null
& icacls.exe 'C:\TTShim' /grant '*S-1-5-32-545:(OI)(CI)M' | Out-Null   # Users: modify

New-Item -ItemType Directory -Force $InstallDir | Out-Null
if (-not $isArm64) { Copy-Item (Join-Path $Here 'WeiLaunch.exe') $InstallDir -Force }
# keep the uninstaller + primitives with the install — the box can then clean
# itself up even after the user deleted the zip (WeChatBridge's cleanup prompt
# points at this copy)
Copy-Item (Join-Path $Here 'Uninstall-CompatLayer.ps1'), (Join-Path $Here 'shim.ps1') $InstallDir -Force

# persist state BEFORE touching the registry so a mid-install failure never
# loses the mode/backup record (install-class reads mode from this file)
$state | ConvertTo-Json | Set-Content (Join-Path $InstallDir 'install-state.json') -Encoding UTF8

& $Shim -Action backup
if (-not $isArm64) { & $Shim -Action install-metadata -Stage $Here }
& $Shim -Action install-class -Stage $Here -InstallDir $InstallDir

if (-not $isArm64) {
    foreach ($t in $Targets) {
        $k = Join-Path $Ifeo $t
        New-Item $k -Force | Out-Null
        New-ItemProperty $k -Name Debugger -Value "`"$InstallDir\WeiLaunch.exe`"" -PropertyType String -Force | Out-Null
    }
}

# watchdog: runs as SYSTEM at every boot.
#   x64   -> self-removes the whole layer once the OS grows the real API
#            (build >= 26100), and strips dangling IFEO hooks if our binaries
#            were deleted without uninstalling (a dead Debugger bricks Weixin).
#   ARM64 -> heals the class registrations if Windows Update rewrites them,
#            and cleans up if the binaries are ever deleted.
$guard = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$InstallDir\shim.ps1`" -Action guard -InstallDir `"$InstallDir`""
$guardDesc = if ($isArm64) {
    'WeChatBridge compat-layer watchdog (ARM64): keeps the TransferTarget class registration pointed at the shim.'
} else {
    'WeChatBridge compat-layer watchdog: self-removes on OS >=26100 or when binaries are missing.'
}
Register-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Action $guard `
    -Trigger (New-ScheduledTaskTrigger -AtStartup) `
    -Principal (New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest) `
    -Description $guardDesc `
    -Force | Out-Null

# -- verify --------------------------------------------------------------------
$ok = $true
foreach ($c in 'TransferTarget','TransferTargetWatcher','TransferTargetDiscoveryOptions') {
    $dll = (Get-ItemProperty "HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\$Ns.$c" -Name DllPath -ErrorAction SilentlyContinue).DllPath
    if ($dll -ne "$InstallDir\TransferTargetShim.dll") { $ok = $false; Write-Warning "class $c registration mismatch: $dll" }
}
if (-not $isArm64) {
    foreach ($t in $Targets) {
        $d = (Get-ItemProperty (Join-Path $Ifeo $t) -Name Debugger -ErrorAction SilentlyContinue).Debugger
        if (-not $d) { $ok = $false; Write-Warning "IFEO missing for $t" }
    }
    if (-not (Test-Path "$env:WINDIR\System32\WinMetadata\$Ns.TransferTargetWatcher.winmd")) { $ok = $false; Write-Warning 'winmd missing' }
}
if (-not (Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue)) { $ok = $false; Write-Warning 'watchdog task missing' }

$runningWeixin = @(Get-Process -Name 'Weixin','WeChat' -ErrorAction SilentlyContinue)
Write-Host ''
if ($ok) {
    Write-Host "Compat layer installed (mode=$mode, OS=$build.$ubr)." -ForegroundColor Green
    if ($runningWeixin.Count -gt 0) {
        Write-Host 'IMPORTANT: Weixin is currently running (possibly minimized to the system tray).' -ForegroundColor Yellow
        Write-Host 'You MUST completely quit Weixin from the tray icon and reopen it for the compat layer to take effect.' -ForegroundColor Yellow
    } else {
        Write-Host 'Start Weixin now to activate the share panel.' -ForegroundColor Green
    }
}
else {
    Write-Host 'Installed with warnings — check output above.' -ForegroundColor Yellow
}
Write-Host "Uninstall: powershell.exe -ExecutionPolicy Bypass -File `"$InstallDir\Uninstall-CompatLayer.ps1`""
