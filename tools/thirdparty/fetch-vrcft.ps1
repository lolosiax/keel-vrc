<#
  下载并校验内嵌 VRCFT（VRCFaceTracking）运行时，解压到 .cache/thirdparty/vrcft/<version>/runtime。
  已存在 runtime/VRCFaceTracking.exe 时直接复用缓存；可设置 HTTPS_PROXY 环境变量走代理。
#>
param(
    [string]$CacheRoot = "",
    [string]$Proxy = $env:HTTPS_PROXY
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $here '..\..')).Path
$meta = Get-Content (Join-Path $here 'vrcft.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if (-not $CacheRoot) {
    $CacheRoot = Join-Path $repoRoot '.cache\thirdparty\vrcft'
}
$versionDir = Join-Path $CacheRoot $meta.version
$runtimeDir = Join-Path $versionDir 'runtime'
$exe = Join-Path $runtimeDir 'VRCFaceTracking.exe'
$msix = Join-Path $versionDir ("VRCFaceTracking_{0}_x64.msix" -f $meta.version)

if (Test-Path $exe) {
    Write-Output $runtimeDir
    exit 0
}

New-Item -ItemType Directory -Force -Path $versionDir | Out-Null
$needDownload = $true
if (Test-Path $msix) {
    $existing = Get-Item $msix
    if ($existing.Length -eq $meta.size) {
        $needDownload = $false
    } else {
        Remove-Item $msix -Force
    }
}

if ($needDownload) {
    Write-Host ("下载 VRCFaceTracking {0}: {1}" -f $meta.version, $meta.url)
    $request = @{ Uri = $meta.url; OutFile = $msix; UseBasicParsing = $true }
    if ($Proxy) { $request.Proxy = $Proxy }
    Invoke-WebRequest @request
}

$actual = (Get-FileHash $msix -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actual -ne $meta.sha256.ToLowerInvariant()) {
    Remove-Item $msix -Force
    throw ("SHA-256 不匹配：期望 {0}，实际 {1}" -f $meta.sha256, $actual)
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
if (Test-Path $runtimeDir) {
    Remove-Item $runtimeDir -Recurse -Force
}
[System.IO.Compression.ZipFile]::ExtractToDirectory($msix, $runtimeDir)

# 去掉 MSIX 包元数据，只保留可独立运行的运行时文件
foreach ($name in @('AppxBlockMap.xml', 'AppxSignature.p7x', 'AppxManifest.xml', '[Content_Types].xml')) {
    $path = Join-Path $runtimeDir $name
    if (Test-Path $path) { Remove-Item $path -Force }
}
$metadataDir = Join-Path $runtimeDir 'AppxMetadata'
if (Test-Path $metadataDir) { Remove-Item $metadataDir -Recurse -Force }

if (-not (Test-Path $exe)) {
    throw ("解压后未找到 VRCFaceTracking.exe：{0}" -f $runtimeDir)
}
Write-Output $runtimeDir
