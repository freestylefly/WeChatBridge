# Build and assemble the standalone compat-layer distribution zip.
#   .\package-compat.ps1 [-Version 1.0.0]
[CmdletBinding()]
param(
    [string]$Version = '1.0.0',
    [string]$OutDir = '',
    [string]$SigningThumbprint = '5D4FA84DA21873846053259620653FB595E02761'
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
# The zip carries a Chinese-named top folder so downloaders can recognise
# the compat layer at a glance after extraction.
$stageRoot = Join-Path $OutDir "WeChatBridge-兼容层-$Version"
$stage = Join-Path $stageRoot "微信流兼容层-$Version"
$payload = @(
    "$bin\TransferTargetShim.dll",
    "$bin\WeiLaunch.exe",
    "$bin\Windows.ApplicationModel.DataTransfer.winmd",
    "$Here\shim.ps1",
    "$Here\Install-CompatLayer.ps1",
    "$Here\Uninstall-CompatLayer.ps1",
    "$Here\Install-CompatLayer.cmd",
    "$Here\Uninstall-CompatLayer.cmd",
    "$Here\README-CompatLayer.md"
)
foreach ($f in $payload) { if (-not (Test-Path $f)) { throw "missing payload: $f" } }

Remove-Item $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $stage | Out-Null
Copy-Item $payload $stage

# Sign the native payloads — an unsigned exe on an IFEO Debugger hook is a
# textbook persistence pattern and AVs treat it accordingly. Same dev
# certificate the installer uses; missing cert -> warn, don't fail, so a
# cert-less box can still package for local testing.
$signtool = (Get-Command signtool -ErrorAction SilentlyContinue).Source
if (-not $signtool) {
    $signtool = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
}
$cert = Get-Item "Cert:\CurrentUser\My\$SigningThumbprint" -ErrorAction SilentlyContinue
if ($signtool -and $cert) {
    foreach ($f in "$stage\TransferTargetShim.dll", "$stage\WeiLaunch.exe") {
        & $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $f
        if ($LASTEXITCODE -ne 0) { throw "signtool failed for $f" }
    }
    Write-Host "Signed TransferTargetShim.dll + WeiLaunch.exe"
} else {
    Write-Warning "skipping signing (signtool/cert '$SigningThumbprint' not found) — zip will contain UNSIGNED binaries"
}

$zip = "$stageRoot.zip"
Remove-Item $zip -Force -ErrorAction SilentlyContinue
Compress-Archive -Path $stage -DestinationPath $zip
Write-Host "Built $zip"
Get-ChildItem $zip | Select-Object Name, Length
