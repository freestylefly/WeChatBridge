# Build and assemble the standalone compat-layer distribution zip.
#   .\package-compat.ps1 [-Version 1.0.0]
[CmdletBinding()]
param(
    [string]$Version = '1.0.0',
    [string]$OutDir = ''
)
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
if (-not $OutDir) { $OutDir = Join-Path $Here 'dist' }

Push-Location $Here
try {
    # midlrt writes progress to stderr; merging keeps $ErrorActionPreference=Stop
    # from turning a healthy build log into a NativeCommandError.
    cmd /c "build.cmd 2>&1"
    if ($LASTEXITCODE -ne 0) { throw "build.cmd failed: $LASTEXITCODE" }
} finally { Pop-Location }

$bin = Join-Path $Here 'obj\bin'
$stage = Join-Path $OutDir "WeChatBridge-WeixinCompat-$Version"
$payload = @(
    "$bin\TransferTargetShim.dll",
    "$bin\WeiLaunch.exe",
    "$bin\Windows.ApplicationModel.DataTransfer.winmd",
    "$Here\shim.ps1",
    "$Here\Install-CompatLayer.ps1",
    "$Here\Uninstall-CompatLayer.ps1",
    "$Here\README-CompatLayer.md"
)
foreach ($f in $payload) { if (-not (Test-Path $f)) { throw "missing payload: $f" } }

Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $stage | Out-Null
Copy-Item $payload $stage

$zip = "$stage.zip"
Remove-Item $zip -Force -ErrorAction SilentlyContinue
Compress-Archive -Path "$stage\*" -DestinationPath $zip
Write-Host "Built $zip"
Get-ChildItem $zip | Select-Object Name, Length
