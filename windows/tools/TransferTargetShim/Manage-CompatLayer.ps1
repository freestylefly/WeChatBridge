#Requires -Version 5.1
<#
.SYNOPSIS
  Unified management entry point for the WeChatBridge Weixin share-panel
  compatibility layer. Shared by the unified installer (Burn/MSI), offline UI
  actions (OnboardingWindow / GeneralPane), and automated tests.

.DESCRIPTION
  Applies the exact same OS build + UBR + architecture + native TransferTargets.dll
  decision matrix as CompatLayerStatus.cs:
    - NativeApiMinBuild = 26100, NativeApiMinUbr = 7015
    - x64 >= 26100.7015 & System32\TransferTargets.dll present => native ready
    - x64 < 26100.7015 (or missing TransferTargets.dll) => needs full compat layer
    - ARM64 >= 26100 => slim compat mode (WinRT class registration + watchdog only)
    - ARM64 < 26100 => unsupported (safely skipped without failing install)
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('AutoInstall', 'Install', 'Repair', 'Uninstall', 'AutoUninstall', 'Status')]
    [string]$Action,
    [switch]$Silent,
    [switch]$Force,
    [switch]$ManagedByInstaller,
    [switch]$AutoCleanLeftover,
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim',
    [switch]$DryRun,
    [Nullable[int]]$OverrideBuild,
    [Nullable[int]]$OverrideUbr,
    [ValidateSet('', 'x64', 'arm64')]
    [string]$OverrideArch = '',
    [string]$OverrideHasNativeDll = '',
    [string]$SourceVersion = '',
    [string]$LogPath = ''
)
$ErrorActionPreference = 'Stop'

$NativeApiMinBuild = 26100
$NativeApiMinUbr = 7015
$Ns = 'Windows.ApplicationModel.DataTransfer'
$ClassRoot = 'HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId'
$IfeoRoot = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$ActivatableClasses = @('TransferTarget', 'TransferTargetWatcher', 'TransferTargetDiscoveryOptions')
$HookedImages = @('Weixin.exe', 'shareSender.exe')

$InstallDir = [IO.Path]::GetFullPath($InstallDir.Trim().Trim('"')).TrimEnd('\', '/')
$Here = Split-Path -Parent $PSCommandPath

function Resolve-EffectiveLogPath {
    if ($LogPath) { return $LogPath }
    if ($Action -eq 'Status') { return '' }
    $candidates = @(
        (Join-Path $env:ProgramData 'WeChatBridge\Logs\compat-layer.log'),
        (Join-Path $env:LOCALAPPDATA 'WeChatBridge\Logs\compat-layer.log'),
        (Join-Path ([IO.Path]::GetTempPath()) 'WeChatBridge-compat-layer.log')
    )
    foreach ($candidate in $candidates) {
        if (-not $candidate) { continue }
        try {
            $dir = Split-Path -Parent $candidate
            if ($dir -and -not (Test-Path -LiteralPath $dir)) {
                New-Item -ItemType Directory -Path $dir -Force -ErrorAction Stop | Out-Null
            }
            Add-Content -LiteralPath $candidate -Value '' -Encoding UTF8 -ErrorAction Stop
            return $candidate
        } catch { }
    }
    return ''
}

$EffectiveLogPath = Resolve-EffectiveLogPath

function Write-ManagerLog([string]$Message) {
    if ($EffectiveLogPath) {
        try {
            $dir = Split-Path -Parent $EffectiveLogPath
            if ($dir -and -not (Test-Path -LiteralPath $dir)) {
                New-Item -ItemType Directory -Path $dir -Force | Out-Null
            }
            Add-Content -LiteralPath $EffectiveLogPath -Value ("{0:O} [Manage:{1}] {2}" -f [DateTimeOffset]::UtcNow, $Action, $Message) -Encoding UTF8
        } catch { }
    }
}

function Test-IsAdmin {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    return ([Security.Principal.WindowsPrincipal]$identity).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Format-QuotedArg([string]$Value) {
    if ($null -eq $Value) { return '""' }
    $escaped = $Value.Replace('"', '\"')
    if ($escaped.EndsWith('\')) { $escaped += '.' }
    return "`"$escaped`""
}

function Parse-OptionalBool([string]$Raw, [bool]$DefaultValue) {
    if ([string]::IsNullOrWhiteSpace($Raw)) { return $DefaultValue }
    switch ($Raw.Trim().ToLowerInvariant()) {
        'true'   { return $true }
        '$true'  { return $true }
        '1'      { return $true }
        'yes'    { return $true }
        'false'  { return $false }
        '$false' { return $false }
        '0'      { return $false }
        'no'     { return $false }
        default  { throw "Invalid boolean value for -OverrideHasNativeDll: '$Raw'" }
    }
}

function Get-DebuggerExecutable([string]$CommandLine) {
    if ([string]::IsNullOrWhiteSpace($CommandLine)) { return '' }
    $trimmed = $CommandLine.Trim()
    if ($trimmed -match '^"([^"]+)"') { return [Environment]::ExpandEnvironmentVariables($Matches[1]) }
    if ($trimmed -match '^(\S+)') { return [Environment]::ExpandEnvironmentVariables($Matches[1]) }
    return ''
}

function Get-FileVersionSafe([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $null }
    try { return (Get-Item -LiteralPath $Path).VersionInfo.FileVersion } catch { return $null }
}

function Get-CompatSnapshot {
    $cv = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion' -ErrorAction SilentlyContinue
    $realBuild = if ($cv -and $null -ne $cv.CurrentBuild) { [int]$cv.CurrentBuild } else { [Environment]::OSVersion.Version.Build }
    $realUbr = if ($cv -and $null -ne $cv.UBR) { [int]$cv.UBR } else { 0 }
    $realHasNativeDll = Test-Path -LiteralPath (Join-Path $env:WINDIR 'System32\TransferTargets.dll')

    $cpuArch = (Get-CimInstance Win32_Processor -ErrorAction SilentlyContinue | Select-Object -First 1).Architecture
    $realIsArm64 = ($cpuArch -eq 12) -or ($null -eq $cpuArch -and [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture -eq [System.Runtime.InteropServices.Architecture]::Arm64)

    $build = if ($null -ne $OverrideBuild) { [int]$OverrideBuild } else { $realBuild }
    $ubr = if ($null -ne $OverrideUbr) { [int]$OverrideUbr } else { $realUbr }
    $isArm64 = if ($OverrideArch) { $OverrideArch -eq 'arm64' } else { $realIsArm64 }
    $arch = if ($isArm64) { 'arm64' } else { 'x64' }
    $hasNativeDll = Parse-OptionalBool $OverrideHasNativeDll $realHasNativeDll

    $osProvidesRealApi = ($build -gt $NativeApiMinBuild) -or ($build -eq $NativeApiMinBuild -and $ubr -ge $NativeApiMinUbr)
    $osProvidesUsableApi = (-not $isArm64) -and $osProvidesRealApi -and $hasNativeDll

    $statePath = Join-Path $InstallDir 'install-state.json'
    $stateObj = $null
    if (Test-Path -LiteralPath $statePath -PathType Leaf) {
        try { $stateObj = Get-Content -LiteralPath $statePath -Raw -Encoding UTF8 | ConvertFrom-Json } catch { }
    }

    $evidence = New-Object System.Collections.Generic.List[string]
    $installDirDirs = @($InstallDir, 'C:\Program Files\TransferTargetShim') | Select-Object -Unique
    foreach ($dir in $installDirDirs) {
        if (Test-Path -LiteralPath $dir -PathType Container) {
            $hasInstallArtifact = (Test-Path -LiteralPath (Join-Path $dir 'TransferTargetShim.dll')) -or
                (Test-Path -LiteralPath (Join-Path $dir 'WeiLaunch.exe')) -or
                (Test-Path -LiteralPath (Join-Path $dir 'install-state.json')) -or
                (Test-Path -LiteralPath (Join-Path $dir 'Uninstall-CompatLayer.ps1'))
            if ($hasInstallArtifact) {
                $evidence.Add($dir)
            }
        }
    }
    # Legacy 1.0.8 manual deployment binaries under C:\TTShim (ignore log-only directory).
    foreach ($legacyBin in @('C:\TTShim\TransferTargetShim.dll', 'C:\TTShim\WeiLaunch.exe')) {
        if (Test-Path -LiteralPath $legacyBin -PathType Leaf) {
            $evidence.Add($legacyBin)
        }
    }

    $ifeoHooks = [ordered]@{}
    foreach ($img in $HookedImages) {
        $k = Join-Path $IfeoRoot $img
        $dbg = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
        $exe = Get-DebuggerExecutable $dbg
        $isOurs = [bool]($exe -and ([IO.Path]::GetFileName($exe) -ieq 'WeiLaunch.exe'))
        $ifeoHooks[$img] = [ordered]@{
            debugger = $dbg
            isOurs   = $isOurs
        }
        if ($isOurs) { $evidence.Add("IFEO $img") }
    }

    $classRegs = [ordered]@{}
    $allClassesPointToShim = $true
    foreach ($cls in $ActivatableClasses) {
        $k = Join-Path $ClassRoot "$Ns.$cls"
        $dp = (Get-ItemProperty $k -Name DllPath -ErrorAction SilentlyContinue).DllPath
        $isOurs = [bool]($dp -and ([IO.Path]::GetFileName($dp) -ieq 'TransferTargetShim.dll'))
        $classRegs[$cls] = [ordered]@{
            dllPath = $dp
            isOurs  = $isOurs
        }
        if ($isOurs) { $evidence.Add("$Ns.$cls") }
        else { $allClassesPointToShim = $false }
    }

    $taskState = $null
    try {
        $task = Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue
        if ($task) {
            $taskState = $task.State.ToString()
            $evidence.Add('Task WeChatBridge-CompatGuard')
        }
    } catch { }

    $dllPath = Join-Path $InstallDir 'TransferTargetShim.dll'
    $launcherPath = Join-Path $InstallDir 'WeiLaunch.exe'
    $winmdPath = Join-Path $env:WINDIR "System32\WinMetadata\$Ns.TransferTargetWatcher.winmd"
    $hasEvidence = $evidence.Count -gt 0

    $compatHealthy = $false
    if ($hasEvidence) {
        $dllOk = Test-Path -LiteralPath $dllPath -PathType Leaf
        if ($isArm64) {
            $compatHealthy = $dllOk -and $allClassesPointToShim
        } else {
            $launcherOk = Test-Path -LiteralPath $launcherPath -PathType Leaf
            $ifeoOk = $ifeoHooks['Weixin.exe'].isOurs -and $ifeoHooks['shareSender.exe'].isOurs
            $winmdOk = Test-Path -LiteralPath $winmdPath -PathType Leaf
            $compatHealthy = $dllOk -and $launcherOk -and $allClassesPointToShim -and $ifeoOk -and $winmdOk
        }
    }

    $stateName = if ($osProvidesUsableApi) {
        if ($hasEvidence) { 'CompatLeftover' } else { 'NativeReady' }
    } elseif ($isArm64) {
        if ($build -lt $NativeApiMinBuild) { 'UnsupportedArm64Pre26100' }
        elseif ($compatHealthy) { 'CompatActive' }
        elseif ($hasEvidence) { 'CompatBroken' }
        else { 'NeedsCompatArm64' }
    } else {
        if ($compatHealthy) { 'CompatActive' }
        elseif ($hasEvidence) { 'CompatBroken' }
        else { 'NeedsCompatX64' }
    }

    $runningWeixin = @(Get-Process -Name 'Weixin', 'WeChat' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty ProcessName -Unique)

    return [ordered]@{
        action               = $Action
        osBuild              = $build
        osUbr                = $ubr
        formattedBuild       = if ($ubr -gt 0) { "$build.$ubr" } else { "$build" }
        arch                 = $arch
        isArm64              = $isArm64
        hasNativeDll         = $hasNativeDll
        osProvidesRealApi    = $osProvidesRealApi
        osProvidesUsableApi  = $osProvidesUsableApi
        state                = $stateName
        compatEvidence       = @($evidence)
        installDir           = $InstallDir
        installed            = $hasEvidence
        managedByInstaller   = [bool]($stateObj -and $stateObj.managedByInstaller -eq $true)
        installedMode        = if ($stateObj) { $stateObj.mode } else { $null }
        sourceVersion        = if ($stateObj) { $stateObj.sourceVersion } else { $null }
        dllVersion           = Get-FileVersionSafe $dllPath
        weiLaunchVersion     = Get-FileVersionSafe $launcherPath
        ifeoHooks            = $ifeoHooks
        classRegistrations   = $classRegs
        watchdogTask         = $taskState
        runningWeixin        = $runningWeixin
        dryRun               = $DryRun.IsPresent
        isAdmin              = (Test-IsAdmin)
        logPath              = $EffectiveLogPath
    }
}

function Invoke-ElevatedSelf {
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

$snap = Get-CompatSnapshot

if ($Action -eq 'Status') {
    $snap['decision'] = 'status'
    $snap['plannedActions'] = @()
    Write-Output ($snap | ConvertTo-Json -Depth 6)
    exit 0
}

# Determine planned decision based on Action and system assessment.
$decision = ''
$planned = New-Object System.Collections.Generic.List[string]
$needsWrite = $false
$nonFatalOnError = $false

switch ($Action) {
    'AutoInstall' {
        $nonFatalOnError = $true
        if ($snap.osProvidesUsableApi) {
            if ($snap.installed -and $AutoCleanLeftover) {
                $decision = 'cleanup-leftover'
                $planned.Add('uninstall-leftover-compat-layer')
                $needsWrite = $true
            } elseif ($snap.installed) {
                $decision = 'skip-native-ready-leftover-detected'
                $planned.Add('skip-install-recommend-cleanup')
            } else {
                $decision = 'skip-native-ready'
                $planned.Add('skip-install-native-api-supported')
            }
        } elseif ($snap.isArm64) {
            if ($snap.osBuild -lt $NativeApiMinBuild) {
                $decision = 'skip-unsupported-arm64'
                $planned.Add('skip-install-arm64-pre-26100')
            } else {
                $decision = 'install-arm64-slim'
                $planned.Add('deploy-shim-dll-and-winrt-classes-arm64')
                $planned.Add('register-watchdog-task-arm64')
                $needsWrite = $true
            }
        } else {
            $decision = if ($snap.installed) { 'upgrade-x64-full' } else { 'install-x64-full' }
            $planned.Add('deploy-shim-dll-and-weilaunch-x64')
            $planned.Add('install-winmetadata-winmd')
            $planned.Add('register-winrt-classes-and-ifeo')
            $planned.Add('register-watchdog-task-x64')
            $needsWrite = $true
        }
    }
    'Install' {
        if ($snap.osProvidesUsableApi -and -not $Force) {
            $decision = 'refuse-native-ready'
            $planned.Add('native-api-already-available')
        } elseif ($snap.isArm64 -and $snap.osBuild -lt $NativeApiMinBuild) {
            $decision = 'refuse-unsupported-arm64'
            $planned.Add('arm64-pre-26100-unsupported')
        } else {
            $decision = if ($snap.isArm64) { 'install-arm64-slim' } else { 'install-x64-full' }
            $planned.Add("install-compat-layer-$($snap.arch)")
            $needsWrite = $true
        }
    }
    'Repair' {
        if ($snap.osProvidesUsableApi -and -not $Force) {
            $decision = 'refuse-native-ready'
            $planned.Add('native-api-already-available')
        } elseif ($snap.isArm64 -and $snap.osBuild -lt $NativeApiMinBuild) {
            $decision = 'refuse-unsupported-arm64'
            $planned.Add('arm64-pre-26100-unsupported')
        } else {
            $decision = if ($snap.isArm64) { 'repair-arm64-slim' } else { 'repair-x64-full' }
            $planned.Add("repair-compat-layer-$($snap.arch)")
            $needsWrite = $true
        }
    }
    'Uninstall' {
        if (-not $snap.installed -and -not $Force) {
            $decision = 'skip-not-installed'
            $planned.Add('nothing-to-uninstall')
        } else {
            $decision = 'uninstall'
            $planned.Add('unregister-watchdog-task')
            $planned.Add('remove-ours-ifeo-hooks')
            $planned.Add('remove-or-restore-winrt-classes-and-winmd')
            $planned.Add('remove-compat-files-locked-safe')
            $needsWrite = $true
        }
    }
    'AutoUninstall' {
        $nonFatalOnError = $true
        if (-not $snap.installed) {
            $decision = 'skip-not-installed'
            $planned.Add('nothing-to-uninstall')
        } elseif (-not $snap.managedByInstaller -and -not $Force) {
            $decision = 'skip-not-managed-by-installer'
            $planned.Add('keep-user-managed-compat-layer')
        } else {
            # If running elevated (e.g. SYSTEM in CertificateTrustMsi), ensure no other
            # user still has WeChatBridge.Windows.ShareTarget registered before removing
            # the machine-wide compat layer.
            $otherUsersActive = $false
            if (-not $Force -and -not $DryRun -and (Test-IsAdmin)) {
                try {
                    $remaining = @(Get-AppxPackage -AllUsers -Name 'WeChatBridge.Windows.ShareTarget' -ErrorAction SilentlyContinue)
                    if ($remaining.Count -gt 0) { $otherUsersActive = $true }
                } catch { }
            }
            if ($otherUsersActive) {
                $decision = 'skip-other-users-active'
                $planned.Add('keep-compat-layer-for-other-users')
            } else {
                $decision = 'auto-uninstall'
                $planned.Add('unregister-watchdog-task')
                $planned.Add('remove-ours-ifeo-hooks')
                $planned.Add('remove-or-restore-winrt-classes-and-winmd')
                $planned.Add('remove-compat-files-locked-safe')
                $needsWrite = $true
            }
        }
    }
}

$snap['decision'] = $decision
$snap['plannedActions'] = @($planned)
Write-ManagerLog "state=$($snap.state) os=$($snap.formattedBuild) arch=$($snap.arch) hasNativeDll=$($snap.hasNativeDll) installed=$($snap.installed) managed=$($snap.managedByInstaller) decision=$decision dryRun=$DryRun"

if ($DryRun) {
    Write-Output ($snap | ConvertTo-Json -Depth 6)
    exit 0
}

if (-not $needsWrite) {
    if ($decision -in @('refuse-native-ready', 'refuse-unsupported-arm64')) {
        Write-ManagerLog "Refused action=$Action decision=$decision"
        if (-not $Silent) { Write-Error "Compat action '$Action' refused: $decision (OS=$($snap.formattedBuild), arch=$($snap.arch))." }
        exit 2
    }
    if (-not $Silent) {
        Write-Output ($snap | ConvertTo-Json -Depth 6)
    }
    exit 0
}

# Elevation check only when actual system mutation is required.
if (-not (Test-IsAdmin)) {
    if ($Silent) {
        Write-ManagerLog "Skipping mutation in silent non-elevated context (action=$Action decision=$decision)"
        if ($nonFatalOnError) { exit 0 }
        exit 5
    }
    Invoke-ElevatedSelf
}

$installScript = Join-Path $Here 'Install-CompatLayer.ps1'
$uninstallScript = Join-Path $Here 'Uninstall-CompatLayer.ps1'
if (-not (Test-Path -LiteralPath $uninstallScript)) {
    $fallbackUninstall = Join-Path $InstallDir 'Uninstall-CompatLayer.ps1'
    if (Test-Path -LiteralPath $fallbackUninstall) { $uninstallScript = $fallbackUninstall }
}

try {
    if ($decision -in @('cleanup-leftover', 'uninstall', 'auto-uninstall')) {
        if (-not (Test-Path -LiteralPath $uninstallScript)) {
            throw "Uninstall-CompatLayer.ps1 not found under '$Here' or '$InstallDir'."
        }
        $uParams = @{
            InstallDir = $InstallDir
        }
        if ($Silent) { $uParams['Silent'] = $true }
        if ($EffectiveLogPath) { $uParams['LogPath'] = $EffectiveLogPath }
        & $uninstallScript @uParams
    } else {
        if (-not (Test-Path -LiteralPath $installScript)) {
            throw "Install-CompatLayer.ps1 not found under '$Here'."
        }
        $iParams = @{
            InstallDir = $InstallDir
        }
        $hasOverrides = ($null -ne $OverrideBuild) -or ($null -ne $OverrideUbr) -or (-not [string]::IsNullOrEmpty($OverrideArch)) -or (-not [string]::IsNullOrEmpty($OverrideHasNativeDll))
        if ($Force -or $Action -eq 'Repair' -or $hasOverrides) { $iParams['Force'] = $true }
        if ($Silent) { $iParams['Silent'] = $true }
        if ($ManagedByInstaller) { $iParams['ManagedByInstaller'] = $true }
        if ($SourceVersion) { $iParams['SourceVersion'] = $SourceVersion }
        if ($EffectiveLogPath) { $iParams['LogPath'] = $EffectiveLogPath }
        & $installScript @iParams
    }
    Write-ManagerLog "Action completed successfully (decision=$decision)"
    exit 0
}
catch {
    Write-ManagerLog "ERROR during decision=${decision}: $($_.Exception.ToString())"
    if ($nonFatalOnError -and $Silent) {
        # Never cause an MSI 1603 rollback during installer auto-compat steps.
        exit 0
    }
    if ($_.Exception.Message -like 'IFEO_BLOCKED:*') {
        # Dedicated code so the app can tell the user which security software to allow.
        if (-not $Silent) { Write-Error $_.Exception.Message }
        exit 7
    }
    throw
}
