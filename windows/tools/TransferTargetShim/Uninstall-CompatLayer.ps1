#Requires -Version 5.1
<#
.SYNOPSIS
  Remove the Weixin share-panel compatibility layer installed by
  Install-CompatLayer.ps1. Self-elevates. Order matters: IFEO hooks are
  removed BEFORE files so Weixin never dies on a dangling Debugger.
#>
param(
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim',
    [switch]$KeepWorkDir
)
$ErrorActionPreference = 'Stop'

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
$Ifeo = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$Targets = 'Weixin.exe', 'shareSender.exe'

# 0) watchdog task first — it must not resurrect hooks after we've removed them
Unregister-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Confirm:$false -ErrorAction SilentlyContinue

# 1) IFEO first — restore any pre-existing Debugger backed up at install time,
#    otherwise delete ours. A dead Debugger value bricks Weixin's launch chain.
$stateFile = Join-Path $InstallDir 'install-state.json'
$backup = @{}
if (Test-Path $stateFile) {
    try { $backup = (Get-Content $stateFile -Raw | ConvertFrom-Json).ifeoBackup } catch { }
}
foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    if (-not (Test-Path $k)) { continue }
    $prior = $backup.$t
    # never restore a Debugger whose target no longer exists — that would brick Weixin too
    $priorExe = if ($prior -match '^"([^"]+)"') { $Matches[1] } elseif ($prior -match '^(\S+)') { $Matches[1] } else { $null }
    if ($prior -and $priorExe -and (Test-Path ([Environment]::ExpandEnvironmentVariables($priorExe)))) {
        Set-ItemProperty $k -Name Debugger -Value $prior
        "IFEO $t : restored pre-existing Debugger"
    } else {
        if ($prior) { Write-Warning "IFEO $t : backed-up Debugger target '$priorExe' is gone — removing instead of restoring" }
        Remove-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue
        "IFEO $t : Debugger removed"
    }
}

Get-Process shareSender -ErrorAction SilentlyContinue | Stop-Process -Force

# 2) classes + files + winmd via the shared script (keeps ACL restore logic)
if (Test-Path $Shim) {
    & $Shim -Action uninstall -InstallDir $InstallDir
} else {
    Write-Warning 'shim.ps1 not found — removing install dir only'
    Remove-Item $InstallDir -Recurse -Force -ErrorAction SilentlyContinue
}
Remove-Item $stateFile -Force -ErrorAction SilentlyContinue

if (-not $KeepWorkDir) {
    Remove-Item 'C:\TTShim' -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host 'Compat layer removed. Restart Weixin — its share panel falls back to the OS-provided behaviour.' -ForegroundColor Green
