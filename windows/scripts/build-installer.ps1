[CmdletBinding()]
param(
    [string]$Version = '1.0.9',
    [string]$DistDirectory = '',
    [string]$WixExtensionDirectory = $env:WECHATBRIDGE_WIXEXT,
    [string]$SigningThumbprint = '5D4FA84DA21873846053259620653FB595E02761',
    [string]$CnbRepo = '',
    [string]$ReleaseNotes = '',
    [int]$MinimumOsBuild = 19041,
    [switch]$SkipPublish
)
$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($CnbRepo)) {
    $CnbRepo = $env:WCB_CNB_REPO
}
if ([string]::IsNullOrWhiteSpace($CnbRepo)) {
    $CnbRepo = 'xiangming-ai/WeChatBridge'
}
$CnbRepo = $CnbRepo.Trim().Trim('/')
if ($MinimumOsBuild -le 0) { throw 'MinimumOsBuild must be a positive integer.' }
if (-not $DistDirectory) {
    $DistDirectory = Join-Path $PSScriptRoot '..\artifacts\dist-unified'
}
if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw 'Version must have three numeric components.' }
if (-not $WixExtensionDirectory) {
    $WixExtensionDirectory = Join-Path $env:USERPROFILE '.wix\extensions'
}
if (-not (Test-Path -LiteralPath $WixExtensionDirectory)) {
    throw "WiX extension directory not found: pass -WixExtensionDirectory or set env:WECHATBRIDGE_WIXEXT (global install: 'wix extension add --global WixToolset.Util.wixext WixToolset.UI.wixext WixToolset.BootstrapperApplications.wixext WixToolset.Netfx.wixext')."
}
# Two on-disk layouts: a hand-unpacked nupkg tree (<pkg>\wixext6\<asm>) and the
# `wix extension add --global` cache (<pkg>\<version>\wixext6\<asm>).
function Get-WixExtension([string[]]$PackageIds, [string]$Assembly) {
    foreach ($id in $PackageIds) {
        $direct = Join-Path $WixExtensionDirectory "$($id.ToLowerInvariant())\wixext6\$Assembly"
        if (Test-Path -LiteralPath $direct) { return $direct }
        $hit = Get-ChildItem -LiteralPath (Join-Path $WixExtensionDirectory $id) -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '^\d+\.\d+' } |
            Sort-Object { [version]$_.Name } -Descending |
            ForEach-Object { Join-Path $_.FullName "wixext6\$Assembly" } |
            Where-Object { Test-Path -LiteralPath $_ } |
            Select-Object -First 1
        if ($hit) { return $hit }
    }
    throw "WiX extension $($PackageIds[0]) not found under $WixExtensionDirectory"
}
function Find-DumpbinExe {
    $onPath = (Get-Command dumpbin.exe -ErrorAction SilentlyContinue).Source
    if ($onPath -and (Test-Path -LiteralPath $onPath)) { return $onPath }

    $vsRoots = New-Object System.Collections.Generic.List[string]
    $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
    if (Test-Path -LiteralPath $vswhere) {
        $found = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath 2>$null
        foreach ($line in @($found)) {
            if ($line -and (Test-Path -LiteralPath $line)) { $vsRoots.Add($line.Trim()) }
        }
    }
    foreach ($fallback in @(
        'C:\Program Files\Microsoft Visual Studio\2022\Enterprise',
        'C:\Program Files\Microsoft Visual Studio\2022\Professional',
        'C:\Program Files\Microsoft Visual Studio\2022\Community',
        'C:\Program Files\Microsoft Visual Studio\2022\BuildTools',
        'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    )) {
        if ((Test-Path -LiteralPath $fallback) -and -not $vsRoots.Contains($fallback)) {
            $vsRoots.Add($fallback)
        }
    }
    foreach ($root in $vsRoots) {
        $hit = Get-ChildItem -Path (Join-Path $root 'VC\Tools\MSVC\*\bin\Hostx64\x64\dumpbin.exe') -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
        if ($hit) { return $hit }
    }
    throw 'dumpbin.exe not found: install Visual Studio C++ x64 build tools to verify /MT static CRT.'
}
function Assert-StaticCrtImports([string]$DumpbinPath, [string]$BinaryPath) {
    if (-not (Test-Path -LiteralPath $BinaryPath -PathType Leaf)) {
        throw "Cannot inspect imports: missing binary '$BinaryPath'"
    }
    $output = & $DumpbinPath /nologo /imports $BinaryPath 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "dumpbin /imports failed for '$BinaryPath' (exit $LASTEXITCODE): $($output -join ' ')"
    }
    $importedDlls = New-Object System.Collections.Generic.List[string]
    foreach ($line in $output) {
        if ($line -match '^\s{2,}([A-Za-z0-9_.\-]+\.dll)\s*$') {
            $dll = $Matches[1]
            if (-not $importedDlls.Contains($dll)) { $importedDlls.Add($dll) }
        }
    }
    $forbidden = @($importedDlls | Where-Object {
        $_ -match '^(?i)(VCRUNTIME\d*(_\d+)?|MSVCP\d*(_\d+)?|UCRTBASE|API-MS-WIN-CRT-[A-Z0-9_\-]+)\.dll$'
    })
    if ($forbidden.Count -gt 0) {
        throw "Dynamic CRT dependency detected (VCRT=True) in '$([IO.Path]::GetFileName($BinaryPath))': $($forbidden -join ', '). Rebuild with /MT."
    }
    Write-Output ("Verified static CRT (VCRT=False): {0} ({1} imports)" -f [IO.Path]::GetFileName($BinaryPath), $importedDlls.Count)
}

if ([version]$Version -lt [version]'1.0.1') { throw 'Version must be at least 1.0.1: existing Windows application files already use version 1.0.0.' }
$signtool = (Get-Command signtool -ErrorAction SilentlyContinue).Source
if (-not $signtool) {
    # CI runners and minimal dev boxes lack signtool on PATH; it always ships
    # with the Windows SDK signing tools under Windows Kits.
    $signtool = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $signtool -or -not (Test-Path -LiteralPath $signtool)) {
    throw 'signtool.exe not found: install the Windows SDK signing tools.'
}
$dumpbin = Find-DumpbinExe

$repositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$DistDirectory = [IO.Path]::GetFullPath((Join-Path $DistDirectory "WeChatBridge-$Version"))
$buildDirectory = Join-Path $repositoryRoot "windows\artifacts\build\WeChatBridge-$Version"
$payload = Join-Path $buildDirectory 'payload\x64'
$compatPayload = Join-Path $payload 'compat'
$compatSourceDir = Join-Path $repositoryRoot 'windows\tools\TransferTargetShim'
$compatStage = Join-Path $buildDirectory 'compat-native'
$msiDirectory = Join-Path $repositoryRoot 'windows\packaging\msi'
New-Item -ItemType Directory -Path $payload -Force | Out-Null
New-Item -ItemType Directory -Path $DistDirectory -Force | Out-Null

$certificate = Get-Item "Cert:\CurrentUser\My\$SigningThumbprint"
if (-not $certificate.HasPrivateKey -or $certificate.NotAfter -le (Get-Date)) { throw 'A valid signing certificate with a private key is required.' }
[xml]$helperManifest = Get-Content -LiteralPath (Join-Path $repositoryRoot 'windows\share-target.manifest') -Raw -Encoding UTF8
$helperManifest.assembly.msix.publisher = $certificate.Subject
$helperManifestPath = Join-Path $buildDirectory 'share-target-build.manifest'
$helperManifest.Save($helperManifestPath)

if (-not $SkipPublish) {
    # 1. Pure native C++ ShareTarget helper (/MT, VCRT=False)
    $shareTargetStage = Join-Path $buildDirectory 'share-target'
    & (Join-Path $repositoryRoot 'windows\src\WeChatBridge.ShareTarget\build.cmd') "$Version.0" $helperManifestPath $shareTargetStage
    if ($LASTEXITCODE -ne 0) { throw 'ShareTarget native build failed.' }

    # 2. Pure native C++ TransferTargetShim compat layer (/MT, VCRT=False, synced version)
    & (Join-Path $compatSourceDir 'build.cmd') "$Version.0" $compatStage
    if ($LASTEXITCODE -ne 0) { throw 'TransferTargetShim native build failed.' }

    # 3. Self-contained win-x64 main application
    # win-x64 is pinned deliberately (audit T14: x64-only support). An arm64
    # installer additionally needs an ARM64 build and real-device validation.
    & dotnet publish (Join-Path $repositoryRoot 'windows\src\WeChatBridge.Windows\WeChatBridge.Windows.csproj') -c Release -r win-x64 --self-contained true "-p:Version=$Version" -o $payload --nologo
    if ($LASTEXITCODE -ne 0) { throw 'Main publish failed.' }

    Copy-Item -LiteralPath (Join-Path $shareTargetStage 'WeChatBridge.ShareTarget.exe') -Destination $payload -Force
    Remove-Item -LiteralPath $compatPayload -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Path $compatPayload -Force | Out-Null
    foreach ($nativeCompatFile in @(
        'TransferTargetShim.dll',
        'WeiLaunch.exe',
        'Windows.ApplicationModel.DataTransfer.winmd'
    )) {
        Copy-Item -LiteralPath (Join-Path $compatStage $nativeCompatFile) -Destination $compatPayload -Force
    }
} else {
    New-Item -ItemType Directory -Path $compatPayload -Force | Out-Null
}

# Always refresh the compat management scripts into $payload\compat\.
foreach ($compatScript in @(
    'shim.ps1',
    'Install-CompatLayer.ps1',
    'Uninstall-CompatLayer.ps1',
    'Manage-CompatLayer.ps1'
)) {
    Copy-Item -LiteralPath (Join-Path $compatSourceDir $compatScript) -Destination $compatPayload -Force
}

# Verify minimal runtime compat payload completeness.
foreach ($requiredCompatFile in @(
    'TransferTargetShim.dll',
    'WeiLaunch.exe',
    'Windows.ApplicationModel.DataTransfer.winmd',
    'shim.ps1',
    'Install-CompatLayer.ps1',
    'Uninstall-CompatLayer.ps1',
    'Manage-CompatLayer.ps1'
)) {
    if (-not (Test-Path -LiteralPath (Join-Path $compatPayload $requiredCompatFile) -PathType Leaf)) {
        throw "Missing bundled compat payload file: compat\$requiredCompatFile"
    }
}

# Stale helpers from builds that predated the single-directory or native C++ layout must not
# reach the installer: the payload is reused incrementally between versions.
Remove-Item -LiteralPath (Join-Path $payload 'share-target') -Recurse -Force -ErrorAction SilentlyContinue
foreach ($staleShareTargetFile in @(
    'WeChatBridge.ShareTarget.dll',
    'WeChatBridge.ShareTarget.deps.json',
    'WeChatBridge.ShareTarget.runtimeconfig.json',
    'WeChatBridge.ShareTarget.pdb'
)) {
    Remove-Item -LiteralPath (Join-Path $payload $staleShareTargetFile) -Force -ErrorAction SilentlyContinue
}

# Synchronized version check across main app, ShareTarget helper, and compat native binaries.
foreach ($applicationFile in @(
    'WeChatBridge.Windows.exe', 'WeChatBridge.Windows.dll', 'WeChatBridge.Windows.Core.dll',
    'WeChatBridge.ShareTarget.exe',
    'compat\TransferTargetShim.dll', 'compat\WeiLaunch.exe'
)) {
    $file = Get-Item -LiteralPath (Join-Path $payload $applicationFile)
    if ([version]$file.VersionInfo.FileVersion -ne [version]"$Version.0") {
        throw "Application file version does not match installer version: $applicationFile ($($file.VersionInfo.FileVersion))"
    }
}

# Enforce static CRT (/MT, VCRT=False) on all native C++ binaries.
foreach ($nativeBinary in @(
    (Join-Path $payload 'WeChatBridge.ShareTarget.exe'),
    (Join-Path $compatPayload 'TransferTargetShim.dll'),
    (Join-Path $compatPayload 'WeiLaunch.exe')
)) {
    Assert-StaticCrtImports -DumpbinPath $dumpbin -BinaryPath $nativeBinary
}

foreach ($runtimeFile in @('hostfxr.dll','hostpolicy.dll','coreclr.dll','PresentationFramework.dll')) {
    if (-not (Test-Path (Join-Path $payload $runtimeFile))) { throw "Missing embedded runtime: $runtimeFile" }
}
$certDirectory = Join-Path $payload 'certs'
New-Item -ItemType Directory -Path $certDirectory -Force | Out-Null
Export-Certificate -Cert $certificate -FilePath (Join-Path $certDirectory 'WeChatBridge.Windows.Dev.cer') -Force | Out-Null
$issuer = Get-ChildItem Cert:\CurrentUser\My | Where-Object Subject -eq $certificate.Issuer | Sort-Object NotAfter -Descending | Select-Object -First 1
if (-not $issuer) { throw 'The public issuing certificate was not found.' }
Export-Certificate -Cert $issuer -FilePath (Join-Path $certDirectory 'WeChatBridge.Windows.Dev.Root.cer') -Force | Out-Null
# Pin what the build attested: Register-ShareTarget.ps1 refuses any payload
# certificate whose thumbprint does not match this file.
[IO.File]::WriteAllText(
    (Join-Path $certDirectory 'fingerprints.json'),
    ([ordered]@{ leaf = $certificate.Thumbprint; root = $issuer.Thumbprint } | ConvertTo-Json))
Copy-Item -LiteralPath (Join-Path $msiDirectory 'Register-ShareTarget.ps1'), (Join-Path $msiDirectory 'Unregister-ShareTarget.ps1') -Destination $payload -Force
Copy-Item -LiteralPath (Join-Path $repositoryRoot 'LICENSE') -Destination (Join-Path $payload 'LICENSE.txt') -Force
$license = [IO.File]::ReadAllText((Join-Path $repositoryRoot 'LICENSE')).Replace('\','\\').Replace('{','\{').Replace('}','\}').Replace("`r",'').Replace("`n",'\par ')
[IO.File]::WriteAllText((Join-Path $payload 'LICENSE.rtf'), ('{\rtf1\ansi\deff0{\fonttbl{\f0 Segoe UI;}}\f0\fs20 '+$license+'}'))
$assets = Join-Path $payload 'Assets'
New-Item -ItemType Directory -Path $assets -Force | Out-Null
Get-ChildItem (Join-Path $repositoryRoot 'windows\packaging\SparsePackage\Assets') -File | Copy-Item -Destination $assets -Force
$msix = Join-Path $payload 'WeChatBridge.ShareTarget.msix'
& (Join-Path $PSScriptRoot 'pack-msix.ps1') -Publisher $certificate.Subject -Version "$Version.0" -OutputPath $msix -ExternalContentDirectory $payload
& (Join-Path $PSScriptRoot 'Test-SharePackage.ps1') -InstallRoot $payload

$mainExe = Join-Path $payload 'WeChatBridge.Windows.exe'
$shareTargetExe = Join-Path $payload 'WeChatBridge.ShareTarget.exe'
$compatDll = Join-Path $compatPayload 'TransferTargetShim.dll'
$compatLauncher = Join-Path $compatPayload 'WeiLaunch.exe'

foreach ($file in @($mainExe, $shareTargetExe, $compatDll, $compatLauncher, $msix)) {
    & $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $file
    if ($LASTEXITCODE -ne 0) { throw "Signing failed: $file" }
}

$util = Get-WixExtension 'WixToolset.Util.wixext' 'WixToolset.Util.wixext.dll'
$ui = Get-WixExtension 'WixToolset.UI.wixext' 'WixToolset.UI.wixext.dll'
$trustMsi = Join-Path $DistDirectory "WeChatBridge-$Version-CertificateTrust.msi"
& wix build (Join-Path $msiDirectory 'CertificateTrust.wxs') -ext $util -arch x64 -d "MsiVersion=$Version.0" -d "PayloadDir=$payload" -o $trustMsi
if ($LASTEXITCODE -ne 0) { throw 'Certificate trust prerequisite build failed.' }
& $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $trustMsi
if ($LASTEXITCODE -ne 0) { throw 'Certificate trust prerequisite signing failed.' }

$msi = Join-Path $DistDirectory "WeChatBridge-$Version-Windows.msi"
& wix build (Join-Path $msiDirectory 'Package.wxs') -ext $util -ext $ui -arch x64 -d "MsiVersion=$Version.0" -d "PayloadDir=$payload" -o $msi
if ($LASTEXITCODE -ne 0) { throw 'MSI build failed.' }
& $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $msi
if ($LASTEXITCODE -ne 0) { throw 'MSI signing failed.' }

& (Join-Path $msiDirectory 'build-bundle.ps1') -Arch x64 -Version $Version -DistDir $DistDirectory -PayloadDir (Join-Path $buildDirectory 'payload') -SelfContained -CertificateTrustMsiPath $trustMsi -WixExtensionDirectory $WixExtensionDirectory
$setup = Join-Path $DistDirectory "WeChatBridge-$Version-Windows-Setup.exe"

# Burn needs both its cached engine and the full self-contained bundle signed.
$signingDirectory = Join-Path $buildDirectory 'signing'
New-Item -ItemType Directory -Path $signingDirectory -Force | Out-Null
$engine = Join-Path $signingDirectory "WeChatBridge-$Version-engine.exe"
$reattached = Join-Path $signingDirectory "WeChatBridge-$Version-signed-bundle.exe"
& wix burn detach $setup -engine $engine
if ($LASTEXITCODE -ne 0) { throw 'Burn engine extraction failed.' }
& $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $engine
if ($LASTEXITCODE -ne 0) { throw 'Burn engine signing failed.' }
& wix burn reattach $setup -engine $engine -o $reattached
if ($LASTEXITCODE -ne 0) { throw 'Signed Burn engine reattachment failed.' }
for ($copyTry = 1; $copyTry -le 8; $copyTry++) {
    try {
        Copy-Item -LiteralPath $reattached -Destination $setup -Force
        break
    } catch {
        if ($copyTry -eq 8) { throw }
        Start-Sleep -Seconds 1
    }
}
& $signtool sign /fd SHA256 /sha1 $SigningThumbprint /s My /tr http://timestamp.digicert.com /td sha256 $setup
if ($LASTEXITCODE -ne 0) { throw 'Setup signing failed.' }

foreach ($file in @($mainExe, $shareTargetExe, $compatDll, $compatLauncher, $msix, $trustMsi, $msi, $engine, $setup)) {
    $signature = Get-AuthenticodeSignature -LiteralPath $file
    if ($signature.Status -ne 'Valid') { throw "Signature validation failed: $file ($($signature.Status))" }
}
if (Get-ChildItem $payload -Recurse -File | Where-Object Extension -in '.pfx','.p12','.key','.pem') { throw 'Private signing material must never be packaged.' }
Get-ChildItem $DistDirectory -Filter '*.wixpdb' | Move-Item -Destination $buildDirectory -Force
$hashes = foreach ($file in @($trustMsi, $msi, $setup)) { (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash + '  ' + [IO.Path]::GetFileName($file) }
$sha256SumsPath = Join-Path $DistDirectory 'SHA256SUMS.txt'
$hashes | Set-Content -LiteralPath $sha256SumsPath -Encoding ascii

# Generate auto-update manifest (windows-latest.json, UTF-8 without BOM) and
# cross-check its installer.sha256 against SHA256SUMS.txt on disk.
$tag = "v$Version"
$setupFileName = [IO.Path]::GetFileName($setup)
$setupItem = Get-Item -LiteralPath $setup
$setupSha256 = (Get-FileHash -LiteralPath $setup -Algorithm SHA256).Hash.ToLowerInvariant()
$manifestObject = [ordered]@{
    schemaVersion  = 1
    version        = $Version
    tag            = $tag
    publishedAt    = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [System.Globalization.CultureInfo]::InvariantCulture)
    notes          = $ReleaseNotes
    minimumOsBuild = $MinimumOsBuild
    installer      = [ordered]@{
        fileName = $setupFileName
        size     = [long]$setupItem.Length
        sha256   = $setupSha256
        urls     = @(
            "https://cnb.cool/$CnbRepo/-/releases/latest/download/$setupFileName",
            "https://github.com/freestylefly/WeChatBridge/releases/latest/download/$setupFileName"
        )
    }
}
$manifestPath = Join-Path $DistDirectory 'windows-latest.json'
$manifestJson = ($manifestObject | ConvertTo-Json -Depth 5) + "`n"
[IO.File]::WriteAllText($manifestPath, $manifestJson, (New-Object System.Text.UTF8Encoding($false)))

$parsedManifest = [IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false))) | ConvertFrom-Json
$manifestSha256 = [string]$parsedManifest.installer.sha256
if ($manifestSha256 -notmatch '^[0-9a-f]{64}$') {
    throw "Invalid installer.sha256 in windows-latest.json: '$manifestSha256'"
}
$sumsSha256 = $null
foreach ($sumLine in (Get-Content -LiteralPath $sha256SumsPath -Encoding ascii)) {
    if ($sumLine -match '^([0-9A-Fa-f]{64})\s+\*?(.+?)\s*$') {
        if ($Matches[2].Equals($setupFileName, [System.StringComparison]::OrdinalIgnoreCase)) {
            $sumsSha256 = $Matches[1]
            break
        }
    }
}
if (-not $sumsSha256) {
    throw "Entry for '$setupFileName' not found in SHA256SUMS.txt."
}
if (-not $manifestSha256.Equals($sumsSha256, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "SHA-256 mismatch between windows-latest.json ($manifestSha256) and SHA256SUMS.txt ($sumsSha256) for '$setupFileName'."
}

# Distribution zips: each artifact in its own zip so every download stays a
# plain zip (Feishu attachment, chat, etc.) and nobody pulls a 120MB bundle
# just for the Setup.exe. All zips land in one release folder so the dist
# root stays tidy and the whole folder can be handed off as-is.
$distRoot = [IO.Path]::GetDirectoryName($DistDirectory)
$releaseFolder = Join-Path $distRoot "WeChatBridge-$Version-Windows发布包"
Remove-Item -LiteralPath $releaseFolder -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $releaseFolder -Force | Out-Null
$zipStageRoot = Join-Path $buildDirectory 'zipstage'
foreach ($file in @($setup, $msi, $trustMsi)) {
    $base = [IO.Path]::GetFileNameWithoutExtension($file)
    $zipStage = Join-Path $zipStageRoot $base
    Remove-Item -LiteralPath $zipStage -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Path $zipStage -Force | Out-Null
    Copy-Item -LiteralPath $file, (Join-Path $DistDirectory 'SHA256SUMS.txt') -Destination $zipStage -Force
    $distZip = Join-Path $releaseFolder "$base.zip"
    Remove-Item -LiteralPath $distZip -Force -ErrorAction SilentlyContinue
    Compress-Archive -LiteralPath $zipStage -DestinationPath $distZip
    Write-Output "Distribution zip:   $distZip"
}
Write-Output "Release folder:    $releaseFolder"
Write-Output "Offline installer: $setup"
Write-Output "Update manifest:   $manifestPath"
