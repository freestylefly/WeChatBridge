#Requires -Version 5.1
<#
.SYNOPSIS
  Install or upgrade the Weixin share-panel compatibility layer:
    - x64 Windows < 26100.7015 (or missing System32\TransferTargets.dll):
      full layer (IFEO, winmd, WinRT classes, watchdog)
    - ARM64 Windows >= 26100:
      slim layer (WinRT class registration + watchdog only)

  Supports both standalone runs (self-elevates via UAC) and silent invocation
  from the unified WeChatBridge installer / Manage-CompatLayer.ps1.
#>
param(
    [switch]$Force,
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim',
    [switch]$Silent,
    [switch]$ManagedByInstaller,
    [string]$SourceVersion = '',
    [string]$LogPath = ''
)
$ErrorActionPreference = 'Stop'

function Write-CompatLog([string]$Message) {
    if ($LogPath) {
        try {
            $dir = Split-Path -Parent $LogPath
            if ($dir -and -not (Test-Path -LiteralPath $dir)) {
                New-Item -ItemType Directory -Path $dir -Force | Out-Null
            }
            Add-Content -LiteralPath $LogPath -Value ("{0:O} [Install] {1}" -f [DateTimeOffset]::UtcNow, $Message) -Encoding UTF8
        } catch { }
    }
    if (-not $Silent) {
        Write-Host $Message
    }
}

function Get-SecuritySoftware {
    # Process name -> product; these suites block IFEO Debugger writes by default.
    $known = [ordered]@{
        HipsDaemon = 'Huorong'; HipsTray = 'Huorong'; usysdiag = 'Huorong'
        ZhuDongFangYu = '360'; '360Tray' = '360'; '360sd' = '360'
        QQPCRTP = 'Tencent PC Manager'; QQPCTray = 'Tencent PC Manager'
        kxescore = 'Kingsoft Duba'; kxetray = 'Kingsoft Duba'
    }
    $found = New-Object System.Collections.Generic.List[string]
    foreach ($name in $known.Keys) {
        if ((Get-Process -Name $name -ErrorAction SilentlyContinue) -and -not $found.Contains($known[$name])) {
            $found.Add($known[$name])
        }
    }
    return $found
}

function Format-QuotedArg([string]$Value) {
    if ($null -eq $Value) { return '""' }
    $escaped = $Value.Replace('"', '\"')
    if ($escaped.EndsWith('\')) { $escaped += '.' }
    return "`"$escaped`""
}

# -- self-elevate --------------------------------------------------------------
$principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    if ($Silent) {
        throw 'Administrator privileges are required for silent compat-layer installation.'
    }
    $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Format-QuotedArg $PSCommandPath))
    foreach ($kv in $MyInvocation.BoundParameters.GetEnumerator()) {
        if ($kv.Value -is [switch]) {
            if ($kv.Value.IsPresent) { $argList += "-$($kv.Key)" }
        } else {
            $argList += "-$($kv.Key)"
            $argList += (Format-QuotedArg ([string]$kv.Value))
        }
    }
    $p = Start-Process powershell.exe -Verb RunAs -ArgumentList $argList -Wait -PassThru
    exit $p.ExitCode
}

function Ensure-FileOpsType {
    if ('TTShim.FileOps' -as [type]) { return }
    Add-Type -Namespace TTShim -Name FileOps -MemberDefinition @'
[DllImport("kernel32.dll", SetLastError=true, CharSet=CharSet.Unicode)]
public static extern bool MoveFileExW(string lpExistingFileName, string lpNewFileName, uint dwFlags);
'@ -ErrorAction Stop
}

function Schedule-DeleteOnReboot([string]$path) {
    try {
        Ensure-FileOpsType
        [TTShim.FileOps]::MoveFileExW($path, $null, 4) | Out-Null
    } catch { }
}

function Copy-FileLockedSafe([string]$Source, [string]$Destination) {
    $srcFull = [IO.Path]::GetFullPath($Source)
    $dstFull = [IO.Path]::GetFullPath($Destination)
    if ([string]::Equals($srcFull, $dstFull, [StringComparison]::OrdinalIgnoreCase)) {
        return $false
    }
    $dstDir = Split-Path -Parent $dstFull
    if ($dstDir -and -not (Test-Path -LiteralPath $dstDir)) {
        New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
    }
    $leaf = [IO.Path]::GetFileName($dstFull)
    Get-ChildItem -LiteralPath $dstDir -Filter "$leaf.old.*" -File -ErrorAction SilentlyContinue | ForEach-Object {
        try { Remove-Item -LiteralPath $_.FullName -Force -ErrorAction Stop } catch { }
    }
    try {
        Copy-Item -LiteralPath $srcFull -Destination $dstFull -Force -ErrorAction Stop
        return $false
    } catch {
        if (-not (Test-Path -LiteralPath $dstFull)) { throw }
        $oldPath = "$dstFull.old.$(Get-Date -Format 'yyyyMMddHHmmss')-$PID"
        [IO.File]::Move($dstFull, $oldPath)
        Schedule-DeleteOnReboot $oldPath
        Copy-Item -LiteralPath $srcFull -Destination $dstFull -Force -ErrorAction Stop
        return $true
    }
}

function Remove-FileLockedSafe([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $false }
    try {
        Remove-Item -LiteralPath $Path -Force -ErrorAction Stop
        return $false
    } catch {
        $oldPath = "$Path.old.$(Get-Date -Format 'yyyyMMddHHmmss')-$PID"
        $target = $Path
        try {
            [IO.File]::Move($Path, $oldPath)
            $target = $oldPath
        } catch { }
        Schedule-DeleteOnReboot $target
        return $true
    }
}

$InstallDir = [IO.Path]::GetFullPath($InstallDir.Trim().Trim('"')).TrimEnd('\', '/')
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
$osProvidesRealApi = ($build -gt 26100) -or ($build -eq 26100 -and $ubr -ge 7015)
$osHasNativeApi = $osProvidesRealApi -and $hasNativeDll
$cpuArch = (Get-CimInstance Win32_Processor -ErrorAction SilentlyContinue | Select-Object -First 1).Architecture
$isArm64 = ($cpuArch -eq 12) -or ($null -eq $cpuArch -and [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture -eq [System.Runtime.InteropServices.Architecture]::Arm64)
$mode = if ($isArm64) { 'arm64' } else { 'x64' }

if ($isArm64) {
    if ($build -lt 26100) {
        throw "ARM64 + OS build $build < 26100 is unsupported — WeChat gates on the OS build before calling the API. Upgrade to Windows 11 24H2+ or use the Windows Share sheet."
    }
}
elseif ($osHasNativeApi -and -not $Force) {
    throw "OS build $build.$ubr already provides native TransferTargets.dll — compat layer not needed (use -Force to override)."
}

# Preserve existing managedByInstaller flag unless explicitly promoted by installer.
$priorStatePath = Join-Path $InstallDir 'install-state.json'
$priorManaged = $false
if (Test-Path -LiteralPath $priorStatePath) {
    try {
        $priorState = Get-Content -LiteralPath $priorStatePath -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($priorState.managedByInstaller -eq $true) { $priorManaged = $true }
    } catch { }
}
$effectiveManaged = $ManagedByInstaller.IsPresent -or $priorManaged

if (-not $SourceVersion) {
    $dllCandidate = Join-Path $Here 'TransferTargetShim.dll'
    if (Test-Path -LiteralPath $dllCandidate) {
        try { $SourceVersion = (Get-Item -LiteralPath $dllCandidate).VersionInfo.FileVersion } catch { }
    }
}

# pre-existing IFEO Debugger on our targets that isn't ours -> abort unless we own it.
$ours = @(
    (Join-Path $InstallDir 'WeiLaunch.exe'),
    'C:\Program Files\TransferTargetShim\WeiLaunch.exe',
    'C:\TTShim\WeiLaunch.exe'
) | Select-Object -Unique

$state = [ordered]@{
    schemaVersion      = 2
    installedAt        = (Get-Date).ToString('o')
    build              = $build
    ubr                = $ubr
    mode               = $mode
    managedByInstaller = $effectiveManaged
    sourceVersion      = $SourceVersion
    sourceDir          = $Here
    installDir         = $InstallDir
    ifeoBackup         = [ordered]@{}
}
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
$payload = @('TransferTargetShim.dll', 'shim.ps1')
if (-not $isArm64) { $payload += 'WeiLaunch.exe', "$Ns.winmd" }
foreach ($f in $payload) {
    if (-not (Test-Path -LiteralPath (Join-Path $Here $f))) {
        throw "payload missing: $f (expected next to this script)"
    }
}

Write-CompatLog "Deploying compat layer (mode=$mode, OS=$build.$ubr, version=$SourceVersion, managed=$effectiveManaged, target=$InstallDir)"

# Stop the lightweight Weixin shareSender plugin that may hold the old DLL;
# never force-kill the main Weixin.exe process.
Get-Process -Name 'shareSender' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue

# Shared work dir: shim logging lives here, must be writable by every user.
New-Item -ItemType Directory -Force 'C:\TTShim' | Out-Null
& icacls.exe 'C:\TTShim' /grant '*S-1-5-32-545:(OI)(CI)M' | Out-Null

# Migrate legacy manual 1.0.8 binaries out of C:\TTShim so stale copies do not linger.
foreach ($legacyBin in @('C:\TTShim\TransferTargetShim.dll', 'C:\TTShim\WeiLaunch.exe')) {
    if (Test-Path -LiteralPath $legacyBin) {
        $deferredLegacy = Remove-FileLockedSafe $legacyBin
        Write-CompatLog "Cleaned legacy binary $legacyBin (deferred=$deferredLegacy)"
    }
}

New-Item -ItemType Directory -Force $InstallDir | Out-Null
$pendingRebootCleanup = $false
if (-not $isArm64) {
    if (Copy-FileLockedSafe (Join-Path $Here 'WeiLaunch.exe') (Join-Path $InstallDir 'WeiLaunch.exe')) {
        $pendingRebootCleanup = $true
    }
}

# Keep self-contained management scripts with the install so offline repair/uninstall always works.
foreach ($scriptName in @('Uninstall-CompatLayer.ps1', 'Install-CompatLayer.ps1', 'Manage-CompatLayer.ps1', 'shim.ps1')) {
    $srcScript = Join-Path $Here $scriptName
    if (Test-Path -LiteralPath $srcScript) {
        Copy-FileLockedSafe $srcScript (Join-Path $InstallDir $scriptName) | Out-Null
    }
}

# Persist state BEFORE touching the registry so a mid-install failure never loses metadata.
$state | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $InstallDir 'install-state.json') -Encoding UTF8

$shimOut = & $Shim -Action backup 2>&1
if ($shimOut) { Write-CompatLog ($shimOut -join '; ') }
if (-not $isArm64) {
    $shimOut = & $Shim -Action install-metadata -Stage $Here 2>&1
    if ($shimOut) { Write-CompatLog ($shimOut -join '; ') }
}
$shimOut = & $Shim -Action install-class -Stage $Here -InstallDir $InstallDir 2>&1
if ($shimOut) {
    $shimText = ($shimOut -join '; ')
    if ($shimText -match 'scheduled for reboot cleanup') { $pendingRebootCleanup = $true }
    Write-CompatLog $shimText
}

$ifeoBlocked = @()
if (-not $isArm64) {
    foreach ($t in $Targets) {
        $k = Join-Path $Ifeo $t
        try {
            New-Item $k -Force | Out-Null
            New-ItemProperty $k -Name Debugger -Value "`"$InstallDir\WeiLaunch.exe`"" -PropertyType String -Force -ErrorAction Stop | Out-Null
        } catch {
            # Security suites (Huorong, 360, ...) deny IFEO Debugger writes even to SYSTEM
            # although the key ACL allows them. Keep going so the rest of the layer is in
            # place, then report a dedicated failure below.
            $ifeoBlocked += $t
            Write-CompatLog "IFEO_BLOCKED: writing $t Debugger failed: $($_.Exception.GetType().Name): $($_.Exception.Message)"
        }
    }
}
if ($ifeoBlocked.Count -gt 0) {
    $blockers = @(Get-SecuritySoftware)
    $blockerText = if ($blockers.Count -gt 0) { $blockers -join ', ' } else { 'unknown' }
    Write-CompatLog "IFEO_BLOCKED: targets=$($ifeoBlocked -join ',') securitySoftware=$blockerText. Allow the change in the security software (or pause its system protection), then run Repair."
    $state['ifeoBlocked'] = @($ifeoBlocked)
    $state['ifeoBlockedBy'] = @($blockers)
    $state | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $InstallDir 'install-state.json') -Encoding UTF8
}

# Watchdog: runs as SYSTEM at every boot.
$guard = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$InstallDir\shim.ps1`" -Action guard -InstallDir `"$InstallDir`""
$guardDesc = if ($isArm64) {
    'WeChatBridge compat-layer watchdog (ARM64): keeps the TransferTarget class registration pointed at the shim.'
} else {
    'WeChatBridge compat-layer watchdog: self-removes on OS >=26100.7015 or when binaries are missing.'
}
Register-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Action $guard `
    -Trigger (New-ScheduledTaskTrigger -AtStartup) `
    -Principal (New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest) `
    -Description $guardDesc `
    -Force | Out-Null

# -- verify --------------------------------------------------------------------
$ok = $true
foreach ($c in 'TransferTarget', 'TransferTargetWatcher', 'TransferTargetDiscoveryOptions') {
    $dll = (Get-ItemProperty "HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\$Ns.$c" -Name DllPath -ErrorAction SilentlyContinue).DllPath
    if ($dll -ne "$InstallDir\TransferTargetShim.dll") { $ok = $false; Write-CompatLog "WARNING: class $c registration mismatch: $dll" }
}
if (-not $isArm64) {
    foreach ($t in $Targets) {
        $d = (Get-ItemProperty (Join-Path $Ifeo $t) -Name Debugger -ErrorAction SilentlyContinue).Debugger
        if (-not $d) { $ok = $false; Write-CompatLog "WARNING: IFEO missing for $t" }
    }
    if (-not (Test-Path -LiteralPath "$env:WINDIR\System32\WinMetadata\$Ns.TransferTargetWatcher.winmd")) {
        $ok = $false
        Write-CompatLog 'WARNING: winmd missing'
    }
}
if (-not (Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue)) {
    $ok = $false
    Write-CompatLog 'WARNING: watchdog task missing'
}

$runningWeixin = @(Get-Process -Name 'Weixin', 'WeChat' -ErrorAction SilentlyContinue)
Write-CompatLog "Install finished: ok=$ok mode=$mode os=$build.$ubr pendingRebootCleanup=$pendingRebootCleanup runningWeixin=$($runningWeixin.Count)"

if (-not $Silent) {
    Write-Host ''
    if ($ok) {
        Write-Host "Compat layer installed (mode=$mode, OS=$build.$ubr)." -ForegroundColor Green
        if ($runningWeixin.Count -gt 0) {
            Write-Host 'IMPORTANT: Weixin is currently running (possibly minimized to the system tray).' -ForegroundColor Yellow
            Write-Host 'You MUST completely quit Weixin from the tray icon and reopen it for the compat layer to take effect.' -ForegroundColor Yellow
        } else {
            Write-Host 'Start Weixin now to activate the share panel.' -ForegroundColor Green
        }
    } else {
        Write-Host 'Installed with warnings — check output above.' -ForegroundColor Yellow
    }
    Write-Host "Uninstall: powershell.exe -ExecutionPolicy Bypass -File `"$InstallDir\Uninstall-CompatLayer.ps1`""
}

if ($ifeoBlocked.Count -gt 0) {
    # Weixin never loads the shim without these hooks, so this is a failed install.
    throw "IFEO_BLOCKED: IFEO Debugger write denied for $($ifeoBlocked -join ', ') (security software: $blockerText). Allow the change, then run Repair."
}
