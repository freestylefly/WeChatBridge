# Build the Burn bootstrapper Setup.exe (runtime check + on-demand download + MSI).
# Requires: WiX 6, Util + BootstrapperApplications extension dlls, built MSIs.
#
#   .\build-bundle.ps1 -Arch x64
#   .\build-bundle.ps1 -Arch arm64
#
# The remote .NET Desktop Runtime payload must be pinned: Hash is the SHA512 of
# the official installer exe (burn verifies SHA512, not SHA1). Bump the table
# below when upgrading the runtime version.
[CmdletBinding()]
param(
  [Parameter(Mandatory)][ValidateSet('x64','arm64')][string]$Arch,
  [string]$Version = '1.0.9',
  [switch]$SelfContained,
  [string]$CertificateTrustMsiPath,
  [string]$WixExtensionDirectory = $env:WECHATBRIDGE_WIXEXT,
  [string]$DistDir = '',
  [string]$PayloadDir = ''
)

$ErrorActionPreference = 'Stop'
if (-not $DistDir) {
  $DistDir = Join-Path $PSScriptRoot '..\..\artifacts\dist-unified'
}
if (-not $PayloadDir) {
  $PayloadDir = Join-Path $DistDir 'payload'
}

if (-not $WixExtensionDirectory) {
  $WixExtensionDirectory = Join-Path $env:USERPROFILE '.wix\extensions'
}
if (-not (Test-Path -LiteralPath $WixExtensionDirectory)) {
  throw "WiX extension directory not found: pass -WixExtensionDirectory or set env:WECHATBRIDGE_WIXEXT (global install: 'wix extension add --global WixToolset.Util.wixext WixToolset.BootstrapperApplications.wixext WixToolset.Netfx.wixext')."
}
# Two on-disk layouts: a hand-unpacked nupkg tree (<pkg>\wixext6\<asm>) and the
# `wix extension add --global` cache (<pkg>\<version>\wixext6\<asm>).
# PackageIds lists every folder alias in play: the global cache uses the real
# package id, a hand-unpacked tree may use the short name (bal vs
# BootstrapperApplications).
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
$exts = @(
  (Get-WixExtension 'WixToolset.Util.wixext' 'WixToolset.Util.wixext.dll'),
  (Get-WixExtension @('WixToolset.BootstrapperApplications.wixext','WixToolset.Bal.wixext') 'WixToolset.BootstrapperApplications.wixext.dll'),
  (Get-WixExtension 'WixToolset.Netfx.wixext' 'WixToolset.Netfx.wixext.dll')
)

# Official .NET Desktop Runtime installers, pinned per arch.
# Hash = SHA512 of the exe (Get-FileHash -Algorithm SHA512).
$Runtime = @{
  x64 = @{
    Name = 'windowsdesktop-runtime-10.0.12-win-x64.exe'
    Url  = 'https://builds.dotnet.microsoft.com/dotnet/WindowsDesktop/10.0.12/windowsdesktop-runtime-10.0.12-win-x64.exe'
    Hash = '0B907E9312867172A4EB82F4B5AB3F7C2D25E27D8349546D77EEB5D5B8CBECAB9EBEBFED189B13E9669DC578D892756C548366DA539D47B3DDAC5EFCB7AE72FE'
    Size = '60032984'
    Ver  = '10.0.12.50000'
  }
  arm64 = @{
    Name = 'windowsdesktop-runtime-10.0.12-win-arm64.exe'
    Url  = 'https://builds.dotnet.microsoft.com/dotnet/WindowsDesktop/10.0.12/windowsdesktop-runtime-10.0.12-win-arm64.exe'
    Hash = '909FFED452C1B45572D558B5DBF088927A57854DCD3844B46701EAD6D4D175FB3F329084FDF9B077AA7CDECAECECCACB95C82870D32D7B8C411638331491C441'
    Size = '54031048'
    Ver  = '10.0.12.50000'
  }
}[$Arch]

if ($Arch -eq 'x64') {
  $msi = Join-Path $DistDir "WeChatBridge-$Version-Windows.msi"
  $out = Join-Path $DistDir "WeChatBridge-$Version-Windows-Setup.exe"
} else {
  $msi = Join-Path $DistDir "WeChatBridge-$Version-Windows-arm64.msi"
  $out = Join-Path $DistDir "WeChatBridge-$Version-Windows-arm64-Setup.exe"
}
$icon = Join-Path $PayloadDir "$Arch\Assets\AppIcon.ico"
if (-not $CertificateTrustMsiPath) {
  $CertificateTrustMsiPath = Join-Path $DistDir "WeChatBridge-$Version-CertificateTrust.msi"
}

foreach ($f in @($msi, $icon, $CertificateTrustMsiPath) + $exts) {
  if (-not (Test-Path $f)) { throw "Missing: $f" }
}

wix build (Join-Path $PSScriptRoot 'Bundle.wxs') `
  -ext $exts[0] -ext $exts[1] -ext $exts[2] `
  -arch $Arch `
  -d "SelfContained=$(if ($SelfContained) { 'yes' } else { 'no' })" `
  -d "RuntimePlatform=$Arch" `
  -d "BundleVersion=$Version.0" `
  -d "IconFile=$icon" `
  -d "LogoFile=$(Join-Path $PayloadDir "$Arch\Assets\Square150x150Logo.png")" `
  -d "ThemeFile=$(Join-Path $PSScriptRoot 'InstallerTheme.xml')" `
  -d "LocalizationFile=$(Join-Path $PSScriptRoot 'Installer.zh-CN.wxl')" `
  -d "MsiPath=$msi" `
  -d "CertificateTrustMsiPath=$CertificateTrustMsiPath" `
  -d "RuntimeName=$($Runtime.Name)" `
  -d "RuntimeUrl=$($Runtime.Url)" `
  -d "RuntimeHash=$($Runtime.Hash)" `
  -d "RuntimeSize=$($Runtime.Size)" `
  -d "RuntimeVersion=$($Runtime.Ver)" `
  -o $out

if ($LASTEXITCODE -ne 0) { throw "WiX bundle build failed: $LASTEXITCODE" }
Write-Host "Built $out"
