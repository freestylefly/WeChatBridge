<#
.SYNOPSIS
    Publish WeChatBridge Windows release artifacts to a cnb.cool Release.

.DESCRIPTION
    Validates local release artifacts (windows-latest.json, Setup.exe, SHA256SUMS.txt)
    for completeness, file size, and SHA-256 consistency, then creates/reuses the
    CNB Release via CNB OpenAPI (https://api.cnb.cool/<CnbRepo>/-/releases) and
    uploads the three assets so clients can fetch them via public login-free URLs.

    Compatible with Windows PowerShell 5.1 and PowerShell 7+.

.EXAMPLE
    .\publish-cnb-release.ps1 -Version 1.1.17 -DryRun

.EXAMPLE
    $env:CNB_TOKEN = '<your-cnb-token>'
    .\publish-cnb-release.ps1 -Version 1.1.17 -DistDirectory 'windows\artifacts\dist-autoupdate\WeChatBridge-1.1.17'
#>
[CmdletBinding()]
param(
    [string]$Version = '',
    [string]$DistDirectory = '',
    [string]$CnbRepo = '',
    [string]$Tag = '',
    [string]$ReleaseNotes = '',
    [string]$Token = $env:CNB_TOKEN,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

# Ensure TLS 1.2 is enabled on Windows PowerShell 5.1.
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

function Resolve-DistDirectory {
    param(
        [string]$RequestedDistDir,
        [string]$RequestedVersion,
        [string]$RepoRoot
    )

    if (-not [string]::IsNullOrWhiteSpace($RequestedDistDir)) {
        $resolved = [IO.Path]::GetFullPath($RequestedDistDir)
        if (-not (Test-Path -LiteralPath $resolved -PathType Container)) {
            throw "DistDirectory not found: $resolved"
        }
        if (Test-Path -LiteralPath (Join-Path $resolved 'windows-latest.json') -PathType Leaf) {
            return $resolved
        }
        if (-not [string]::IsNullOrWhiteSpace($RequestedVersion)) {
            $nested = Join-Path $resolved "WeChatBridge-$RequestedVersion"
            if (Test-Path -LiteralPath $nested -PathType Container) {
                return $nested
            }
        }
        return $resolved
    }

    if ([string]::IsNullOrWhiteSpace($RequestedVersion)) {
        throw 'Either -Version or -DistDirectory must be specified.'
    }

    $candidates = @(
        (Join-Path $RepoRoot "windows\artifacts\dist-autoupdate\WeChatBridge-$RequestedVersion"),
        (Join-Path $RepoRoot "windows\artifacts\dist-unified\WeChatBridge-$RequestedVersion")
    )
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate -PathType Container) {
            return [IO.Path]::GetFullPath($candidate)
        }
    }

    $artifactsRoot = Join-Path $RepoRoot 'windows\artifacts'
    if (Test-Path -LiteralPath $artifactsRoot -PathType Container) {
        $discovered = Get-ChildItem -LiteralPath $artifactsRoot -Directory -Filter 'dist*' -ErrorAction SilentlyContinue |
            ForEach-Object { Join-Path $_.FullName "WeChatBridge-$RequestedVersion" } |
            Where-Object { Test-Path -LiteralPath $_ -PathType Container } |
            ForEach-Object { Get-Item -LiteralPath $_ } |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($discovered) {
            return $discovered.FullName
        }
    }

    throw "Could not locate WeChatBridge-$RequestedVersion dist directory under '$artifactsRoot'. Pass -DistDirectory explicitly."
}

function Get-Sha256SumsMap {
    param([string]$FilePath)

    $map = @{}
    foreach ($line in (Get-Content -LiteralPath $FilePath -Encoding ascii)) {
        if ($line -match '^([0-9A-Fa-f]{64})\s+\*?(.+?)\s*$') {
            $map[$Matches[2]] = $Matches[1].ToLowerInvariant()
        }
    }
    return $map
}

function Invoke-CnbJsonRequest {
    param(
        [string]$Method,
        [string]$Uri,
        [hashtable]$Headers,
        [object]$BodyObject = $null
    )

    $params = @{
        Method          = $Method
        Uri             = $Uri
        Headers         = $Headers
        UseBasicParsing = $true
    }
    if ($null -ne $BodyObject) {
        $jsonBody = $BodyObject | ConvertTo-Json -Depth 6
        $params['Body'] = [Text.Encoding]::UTF8.GetBytes($jsonBody)
        $params['ContentType'] = 'application/json; charset=utf-8'
    }
    return Invoke-RestMethod @params
}

# 1. Resolve repository and dist directory.
if ([string]::IsNullOrWhiteSpace($CnbRepo)) {
    $CnbRepo = $env:WCB_CNB_REPO
}
if ([string]::IsNullOrWhiteSpace($CnbRepo)) {
    $CnbRepo = 'freestylefly/WeChatBridge-Releases'
}
$CnbRepo = $CnbRepo.Trim().Trim('/')

$repositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$resolvedDistDir = Resolve-DistDirectory -RequestedDistDir $DistDirectory -RequestedVersion $Version -RepoRoot $repositoryRoot

# 2. Load and validate windows-latest.json first so -Version can be inferred if omitted.
$manifestPath = Join-Path $resolvedDistDir 'windows-latest.json'
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "Required artifact not found: $manifestPath"
}

$manifestRaw = [IO.File]::ReadAllText($manifestPath, (New-Object System.Text.UTF8Encoding($false)))
try {
    $manifest = $manifestRaw | ConvertFrom-Json
} catch {
    throw "Failed to parse JSON in '$manifestPath': $($_.Exception.Message)"
}

if ([int]$manifest.schemaVersion -ne 1) {
    throw "Unsupported schemaVersion in windows-latest.json: '$($manifest.schemaVersion)' (expected 1)."
}

$manifestVersion = [string]$manifest.version
if ([string]::IsNullOrWhiteSpace($manifestVersion) -or $manifestVersion -notmatch '^\d+\.\d+\.\d+$') {
    throw "Invalid or missing 'version' in windows-latest.json: '$manifestVersion'"
}

if ([string]::IsNullOrWhiteSpace($Version)) {
    $Version = $manifestVersion
} elseif ($Version -ne $manifestVersion) {
    throw "Version mismatch: -Version is '$Version' but windows-latest.json specifies '$manifestVersion'."
}

if ([string]::IsNullOrWhiteSpace($Tag)) {
    $Tag = "v$Version"
}
if ([string]$manifest.tag -ne $Tag) {
    throw "Tag mismatch: target tag is '$Tag' but windows-latest.json specifies '$($manifest.tag)'."
}

if ([string]::IsNullOrWhiteSpace($ReleaseNotes)) {
    if (-not [string]::IsNullOrWhiteSpace([string]$manifest.notes)) {
        $ReleaseNotes = [string]$manifest.notes
    } else {
        $ReleaseNotes = "WeChatBridge $Tag Windows release"
    }
}

# 3. Verify all three required files exist and match size + SHA-256.
$expectedSetupFileName = "WeChatBridge-$Version-Windows-Setup.exe"
$setupPath = Join-Path $resolvedDistDir $expectedSetupFileName
$sumsPath = Join-Path $resolvedDistDir 'SHA256SUMS.txt'

foreach ($requiredPath in @($manifestPath, $setupPath, $sumsPath)) {
    if (-not (Test-Path -LiteralPath $requiredPath -PathType Leaf)) {
        throw "Required artifact not found: $requiredPath"
    }
}

if ($null -eq $manifest.installer) {
    throw "Missing 'installer' section in windows-latest.json."
}
if ([string]$manifest.installer.fileName -ne $expectedSetupFileName) {
    throw "installer.fileName mismatch in windows-latest.json: '$($manifest.installer.fileName)' (expected '$expectedSetupFileName')."
}

$manifestSha256 = [string]$manifest.installer.sha256
if ($manifestSha256 -notmatch '^[0-9a-f]{64}$') {
    throw "installer.sha256 must be 64 lowercase hex characters, got: '$manifestSha256'"
}

$setupItem = Get-Item -LiteralPath $setupPath
$actualSetupSize = [long]$setupItem.Length
$manifestSetupSize = [long]$manifest.installer.size
if ($actualSetupSize -ne $manifestSetupSize) {
    throw "Installer size mismatch for '$expectedSetupFileName': actual=$actualSetupSize bytes, windows-latest.json=$manifestSetupSize bytes."
}

$actualSetupSha256 = (Get-FileHash -LiteralPath $setupPath -Algorithm SHA256).Hash.ToLowerInvariant()
if (-not $actualSetupSha256.Equals($manifestSha256, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "Installer SHA-256 mismatch for '$expectedSetupFileName': actual=$actualSetupSha256, windows-latest.json=$manifestSha256."
}

$sumsMap = Get-Sha256SumsMap -FilePath $sumsPath
if (-not $sumsMap.ContainsKey($expectedSetupFileName)) {
    throw "SHA256SUMS.txt does not contain an entry for '$expectedSetupFileName'."
}
$sumsSetupSha256 = $sumsMap[$expectedSetupFileName]
if (-not $sumsSetupSha256.Equals($manifestSha256, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "SHA-256 mismatch between windows-latest.json ($manifestSha256) and SHA256SUMS.txt ($sumsSetupSha256)."
}
if (-not $sumsSetupSha256.Equals($actualSetupSha256, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "SHA-256 mismatch between actual Setup.exe ($actualSetupSha256) and SHA256SUMS.txt ($sumsSetupSha256)."
}

# 4. Prepare CNB OpenAPI endpoints and public login-free download URLs.
$apiBase = "https://api.cnb.cool/$CnbRepo/-/releases"
$getTagUrl = "$apiBase/tags/$Tag"
$publicLatestManifestUrl = "https://cnb.cool/$CnbRepo/-/releases/latest/download/windows-latest.json"
$publicSetupUrl = "https://cnb.cool/$CnbRepo/-/releases/download/$Tag/$expectedSetupFileName"
$publicSumsUrl = "https://cnb.cool/$CnbRepo/-/releases/download/$Tag/SHA256SUMS.txt"

$assetsToUpload = @(
    [ordered]@{ Name = $expectedSetupFileName; Path = $setupPath; Size = $actualSetupSize; Sha256 = $actualSetupSha256 },
    [ordered]@{ Name = 'SHA256SUMS.txt'; Path = $sumsPath; Size = [long](Get-Item -LiteralPath $sumsPath).Length; Sha256 = (Get-FileHash -LiteralPath $sumsPath -Algorithm SHA256).Hash.ToLowerInvariant() },
    [ordered]@{ Name = 'windows-latest.json'; Path = $manifestPath; Size = [long](Get-Item -LiteralPath $manifestPath).Length; Sha256 = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant() }
)

Write-Output "=== Artifact Verification Passed ==="
Write-Output "DistDirectory : $resolvedDistDir"
Write-Output "Version / Tag : $Version / $Tag"
Write-Output "CNB Repo      : $CnbRepo"
Write-Output "Setup Size    : $actualSetupSize bytes"
Write-Output "Setup SHA-256 : $actualSetupSha256"

if ($DryRun) {
    Write-Output ""
    Write-Output "=== [DryRun] Planned CNB OpenAPI Steps (no write requests sent) ==="
    Write-Output "1. Check existing release: GET  $getTagUrl"
    Write-Output "2. If 404, create release: POST $apiBase"
    Write-Output ("   Body: tag_name={0}, name='WeChatBridge {0}', draft=false, prerelease=false, make_latest='true'" -f $Tag)
    Write-Output "3. For each asset, request upload URL -> PUT binary -> POST verify_url:"
    foreach ($asset in $assetsToUpload) {
        Write-Output ("   - {0} ({1} bytes, sha256={2})" -f $asset.Name, $asset.Size, $asset.Sha256)
        Write-Output "     POST $apiBase/<releaseId>/asset-upload-url"
        Write-Output "     PUT  <upload_url>  (application/octet-stream)"
        Write-Output "     POST <verify_url>"
    }
    Write-Output ""
    Write-Output "=== Public Login-Free Direct Download URLs ==="
    Write-Output "Latest manifest : $publicLatestManifestUrl"
    Write-Output "Installer       : $publicSetupUrl"
    Write-Output "SHA256SUMS      : $publicSumsUrl"
    return
}

# 5. Live publish mode: require CNB_TOKEN (never hardcoded).
if ([string]::IsNullOrWhiteSpace($Token)) {
    throw 'CNB_TOKEN is required for live publishing. Set $env:CNB_TOKEN or pass -Token <token> (or use -DryRun to validate without uploading).'
}

$apiHeaders = @{
    'Authorization' = "Bearer $Token"
    'Accept'        = 'application/vnd.cnb.api+json'
}

# Step 5a: Look up existing release by tag, or create a new release via CNB OpenAPI.
$release = $null
try {
    Write-Output "Checking existing CNB release for tag '$Tag'..."
    $release = Invoke-CnbJsonRequest -Method 'Get' -Uri $getTagUrl -Headers $apiHeaders
    Write-Output "Found existing release: id=$($release.id)"
} catch {
    $statusCode = $null
    if ($_.Exception.Response -and $_.Exception.Response.StatusCode) {
        $statusCode = [int]$_.Exception.Response.StatusCode
    }
    if ($statusCode -ne 404) {
        throw "Failed to query CNB release for tag '$Tag' (HTTP $statusCode): $($_.Exception.Message)"
    }
}

if ($null -eq $release) {
    Write-Output "Creating CNB release '$Tag' at $apiBase ..."
    $createBody = [ordered]@{
        tag_name    = $Tag
        name        = "WeChatBridge $Tag"
        body        = $ReleaseNotes
        draft       = $false
        prerelease  = $false
        make_latest = 'true'
    }
    $release = Invoke-CnbJsonRequest -Method 'Post' -Uri $apiBase -Headers $apiHeaders -BodyObject $createBody
    Write-Output "Created release: id=$($release.id)"
}

$releaseId = [string]$release.id
if ([string]::IsNullOrWhiteSpace($releaseId)) {
    throw 'CNB Release API did not return a valid release id.'
}

# Step 5b: Upload each release asset using CNB's 3-step presigned upload protocol:
#   (1) POST /-/releases/{releaseId}/asset-upload-url -> { upload_url, verify_url }
#   (2) PUT  upload_url with raw file bytes (no Authorization header on presigned COS URL)
#   (3) POST verify_url with Bearer token to finalize the asset on the release
$assetUploadUrlEndpoint = "$apiBase/$releaseId/asset-upload-url"
foreach ($asset in $assetsToUpload) {
    Write-Output ("Uploading asset: {0} ({1} bytes)..." -f $asset.Name, $asset.Size)
    $uploadReqBody = [ordered]@{
        asset_name = $asset.Name
        size       = [long]$asset.Size
        overwrite  = $true
    }
    $uploadMeta = Invoke-CnbJsonRequest -Method 'Post' -Uri $assetUploadUrlEndpoint -Headers $apiHeaders -BodyObject $uploadReqBody
    if ([string]::IsNullOrWhiteSpace([string]$uploadMeta.upload_url)) {
        throw "CNB asset-upload-url did not return upload_url for '$($asset.Name)'."
    }

    Invoke-RestMethod -Method 'Put' -Uri $uploadMeta.upload_url -InFile $asset.Path -ContentType 'application/octet-stream' -UseBasicParsing | Out-Null

    if (-not [string]::IsNullOrWhiteSpace([string]$uploadMeta.verify_url)) {
        Invoke-CnbJsonRequest -Method 'Post' -Uri $uploadMeta.verify_url -Headers $apiHeaders | Out-Null
    }
    Write-Output "Uploaded: $($asset.Name)"
}

Write-Output ""
Write-Output "=== Publish Completed ==="
Write-Output "Latest manifest : $publicLatestManifestUrl"
Write-Output "Installer       : $publicSetupUrl"
Write-Output "SHA256SUMS      : $publicSumsUrl"
