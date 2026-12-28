param(
    [switch]$Worker,
    [string]$ProbePath,
    [string]$ResultPath,
    [string]$MarkerPath,
    [string]$CaseName,
    [string]$ContextName,
    [string]$OutputPath
)

$ErrorActionPreference = 'Stop'
if ($Worker) {
    $stdout = "$ResultPath.stdout"
    $stderr = "$ResultPath.stderr"
    & $ProbePath 1> $stdout 2> $stderr
    $probeExitCode = $LASTEXITCODE
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    [ordered]@{
        case = $CaseName
        context = $ContextName
        user = $identity.Name
        sid = $identity.User.Value
        administratorToken = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
        sessionId = (Get-Process -Id $PID).SessionId
        exitCode = $probeExitCode
        intercepted = Test-Path -LiteralPath $MarkerPath
        stdout = (Get-Content -LiteralPath $stdout -Raw -ErrorAction SilentlyContinue)
        stderr = (Get-Content -LiteralPath $stderr -Raw -ErrorAction SilentlyContinue)
        marker = (Get-Content -LiteralPath $MarkerPath -Raw -ErrorAction SilentlyContinue)
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $ResultPath -Encoding utf8
    exit
}

# Only a uniquely named copy of whoami.exe is intercepted. Existing image keys
# and the deployed Weixin/shareSender compatibility layer are never changed.
$tag = [guid]::NewGuid().ToString('N').Substring(0, 8)
$imageName = "wcb$tag.exe"
$work = Join-Path $env:TEMP "WcbIfeoProbe_$tag"
$registryRelative = "SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options"
$hkcuParent = "HKCU:\$registryRelative"
$hkcu = "$hkcuParent\$imageName"
$hklm = "HKLM:\$registryRelative\$imageName"
$hadHkcuParent = Test-Path -LiteralPath $hkcuParent
$taskName = "WcbIfeoProbe_$tag"
$taskRegistered = $false
$createdHkcu = $false
$createdHklm = $false
$rows = [Collections.Generic.List[object]]::new()
$pwsh = (Get-Process -Id $PID).Path
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$os = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
$existingHooks = @('Weixin.exe', 'shareSender.exe') | ForEach-Object {
    $key = "HKLM:\$registryRelative\$_"
    [ordered]@{ image = $_; exists = Test-Path -LiteralPath $key
        debugger = (Get-ItemProperty -LiteralPath $key -ErrorAction SilentlyContinue).Debugger }
}

if ((Test-Path -LiteralPath $hkcu) -or (Test-Path -LiteralPath $hklm)) {
    throw 'Unique probe key already exists; refusing to change it.'
}
New-Item -ItemType Directory -Path $work | Out-Null
$ProbePath = Join-Path $work $imageName
$sentinel = Join-Path $work 'DebuggerMarker.ps1'
Copy-Item -LiteralPath "$env:WINDIR\System32\whoami.exe" -Destination $ProbePath
@'
param([Parameter(ValueFromRemainingArguments=$true)][string[]]$TargetArguments)
[ordered]@{
    debuggerRan = $true
    user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    targetArguments = $TargetArguments
} | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $PSScriptRoot 'marker.json') -Encoding utf8
'@ | Set-Content -LiteralPath $sentinel -Encoding utf8

try {
    foreach ($case in @('baseline', 'HKCU-only', 'HKLM-only', 'after-removal')) {
        if ($createdHkcu) { Remove-Item -LiteralPath $hkcu -Force; $createdHkcu = $false }
        if ($createdHklm) { Remove-Item -LiteralPath $hklm -Force; $createdHklm = $false }
        $activeKey = switch ($case) { 'HKCU-only' { $hkcu }; 'HKLM-only' { $hklm } }
        if ($activeKey) {
            New-Item -Path $activeKey -Force | Out-Null
            if ($case -eq 'HKCU-only') { $createdHkcu = $true } else { $createdHklm = $true }
        }
        foreach ($context in @('SSH', 'Interactive')) {
            $ResultPath = Join-Path $work "$case-$context.json"
            $MarkerPath = Join-Path $work 'marker.json'
            if (Test-Path -LiteralPath $MarkerPath) { Remove-Item -LiteralPath $MarkerPath -Force }
            if ($activeKey) {
                # Keep Debugger short; long commands invalidated earlier controls.
                $debugger = '"{0}" -NoLogo -NoProfile -File "{1}"' -f $pwsh, $sentinel
                New-ItemProperty -LiteralPath $activeKey -Name Debugger -PropertyType String -Value $debugger -Force | Out-Null
                if ((Get-ItemProperty -LiteralPath $activeKey).Debugger -ne $debugger) {
                    throw 'Registry readback did not match Debugger value.'
                }
            }
            if ($context -eq 'SSH') {
                & $pwsh -NoLogo -NoProfile -File $PSCommandPath -Worker -ProbePath $ProbePath `
                    -ResultPath $ResultPath -MarkerPath $MarkerPath -CaseName $case -ContextName $context
                if ($LASTEXITCODE -ne 0) { throw "Worker failed: $case/$context" }
            } else {
                $arguments = '-NoLogo -NoProfile -File "{0}" -Worker -ProbePath "{1}" -ResultPath "{2}" -MarkerPath "{3}" -CaseName "{4}" -ContextName "{5}"' -f `
                    $PSCommandPath, $ProbePath, $ResultPath, $MarkerPath, $case, $context
                $action = New-ScheduledTaskAction -Execute $pwsh -Argument $arguments
                $principal = New-ScheduledTaskPrincipal -UserId $identity.Name -LogonType Interactive -RunLevel Limited
                Register-ScheduledTask -TaskName $taskName -Action $action -Principal $principal -Force | Out-Null
                $taskRegistered = $true
                Start-ScheduledTask -TaskName $taskName
                $deadline = [DateTime]::UtcNow.AddSeconds(30)
                while (!(Test-Path -LiteralPath $ResultPath) -and [DateTime]::UtcNow -lt $deadline) {
                    Start-Sleep -Milliseconds 200
                }
                if (!(Test-Path -LiteralPath $ResultPath)) { throw "Interactive worker timed out: $case" }
                while ((Get-ScheduledTask -TaskName $taskName).State -eq 'Running' -and [DateTime]::UtcNow -lt $deadline) {
                    Start-Sleep -Milliseconds 200
                }
                Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
                $taskRegistered = $false
            }
            $row = Get-Content -LiteralPath $ResultPath -Raw | ConvertFrom-Json
            $row | Add-Member -NotePropertyName registryPath -NotePropertyValue $activeKey
            $row | Add-Member -NotePropertyName debuggerValue -NotePropertyValue $(if ($activeKey) { (Get-ItemProperty -LiteralPath $activeKey).Debugger } else { $null })
            $rows.Add($row)
        }
    }
} finally {
    if ($taskRegistered) {
        Stop-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
        Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
    }
    if ($createdHkcu) { Remove-Item -LiteralPath $hkcu -Force }
    if ($createdHklm) { Remove-Item -LiteralPath $hklm -Force }
    if (!$hadHkcuParent -and (Test-Path -LiteralPath $hkcuParent)) {
        $parent = Get-Item -LiteralPath $hkcuParent
        if ($parent.SubKeyCount -eq 0 -and $parent.ValueCount -eq 0) { Remove-Item -LiteralPath $hkcuParent -Force }
    }
    # Nonrecursive cleanup, confined to our own GUID directory.
    Get-ChildItem -LiteralPath $work -File | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }
    Remove-Item -LiteralPath $work -Force
}

$hooksAfter = @('Weixin.exe', 'shareSender.exe') | ForEach-Object {
    $key = "HKLM:\$registryRelative\$_"
    [ordered]@{ image = $_; exists = Test-Path -LiteralPath $key
        debugger = (Get-ItemProperty -LiteralPath $key -ErrorAction SilentlyContinue).Debugger }
}
$report = [ordered]@{
    capturedAt = [DateTimeOffset]::Now.ToString('o')
    computer = $env:COMPUTERNAME
    build = $os.CurrentBuild
    ubr = $os.UBR
    registryView = if ([Environment]::Is64BitProcess) { '64-bit' } else { '32-bit' }
    image = $imageName
    results = $rows.ToArray()
    existingHooksBefore = $existingHooks
    existingHooksAfter = $hooksAfter
    existingHooksUnchanged = ($existingHooks | ConvertTo-Json -Compress) -eq ($hooksAfter | ConvertTo-Json -Compress)
    cleanup = [ordered]@{
        hkcuProbeAbsent = !(Test-Path -LiteralPath $hkcu)
        hklmProbeAbsent = !(Test-Path -LiteralPath $hklm)
        taskAbsent = $null -eq (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue)
        probeDirectoryAbsent = !(Test-Path -LiteralPath $work)
    }
}
$json = $report | ConvertTo-Json -Depth 8
if ($OutputPath) { $json | Set-Content -LiteralPath $OutputPath -Encoding utf8 }
$json
if (@($rows | Where-Object { ($_.case -eq 'HKLM-only' -and !$_.intercepted) -or
            ($_.case -in @('baseline', 'after-removal') -and $_.intercepted) }).Count -gt 0) {
    throw 'Positive or negative control failed; inspect the report before drawing conclusions.'
}
