﻿<#
  下载并校验 VRCFT（VRCFaceTracking）官方包，只抽取无头宿主所需的三个托管程序集到 .cache/thirdparty/vrcft/<version>/core。
  vrc-vrcft 的薄 C# 宿主加载 VRCFaceTracking.Core.dll，不打包官方 WinUI 应用与完整运行时。
  已存在 core/VRCFaceTracking.Core.dll 时直接复用缓存；可设置 HTTPS_PROXY 环境变量走代理。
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
$coreDir = Join-Path $versionDir 'core'
$legacyRuntimeDir = Join-Path $versionDir 'runtime'
$coreDll = Join-Path $coreDir 'VRCFaceTracking.Core.dll'
$msix = Join-Path $versionDir ("VRCFaceTracking_{0}_x64.msix" -f $meta.version)
$requiredFiles = @(
    'VRCFaceTracking.Core.dll',
    'Newtonsoft.Json.dll',
    'Microsoft.Extensions.Logging.Abstractions.dll',
    'fti_osc.dll'
)

$coreReady = -not ($requiredFiles | Where-Object { -not (Test-Path (Join-Path $coreDir $_)) })
if ($coreReady) {
    Write-Output $coreDir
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

if (Test-Path $coreDir) {
    Remove-Item $coreDir -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $coreDir | Out-Null

# 旧缓存目录里如果已有完整运行时，直接复制需要的程序集，避免重复解包
if (Test-Path (Join-Path $legacyRuntimeDir 'VRCFaceTracking.Core.dll')) {
    foreach ($name in $requiredFiles) {
        $src = Join-Path $legacyRuntimeDir $name
        if (-not (Test-Path $src)) {
            throw ("旧缓存缺少文件：{0}" -f $src)
        }
        Copy-Item -LiteralPath $src -Destination (Join-Path $coreDir $name) -Force
    }
} else {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($msix)
    try {
        foreach ($name in $requiredFiles) {
            $entry = $zip.Entries | Where-Object { $_.FullName -eq $name } | Select-Object -First 1
            if ($null -eq $entry) {
                throw ("MSIX 中未找到 {0}" -f $name)
            }
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $coreDir $name), $true)
        }
    } finally {
        $zip.Dispose()
    }
}

if (-not (Test-Path $coreDll)) {
    throw ("抽取后未找到 VRCFaceTracking.Core.dll：{0}" -f $coreDir)
}
Write-Output $coreDir
