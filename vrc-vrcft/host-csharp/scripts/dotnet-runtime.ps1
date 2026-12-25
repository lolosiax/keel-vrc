# Download, verify and extract the .NET runtime zip used by the vrc-vrcft thin host.
# Pure ASCII on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI.
param(
    [Parameter(Mandatory = $true)][string]$Url,
    [Parameter(Mandatory = $true)][string]$Sha512,
    [Parameter(Mandatory = $true)][string]$TargetDir,
    [Parameter(Mandatory = $true)][string]$PartFile,
    [string]$Proxy = $env:HTTPS_PROXY
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

try {
    $partDir = Split-Path -Parent $PartFile
    if ($partDir) { New-Item -ItemType Directory -Force -Path $partDir | Out-Null }
    if (Test-Path -LiteralPath $PartFile) { Remove-Item -LiteralPath $PartFile -Force }

    $request = @{ Uri = $Url; OutFile = $PartFile; UseBasicParsing = $true }
    if ($Proxy) { $request.Proxy = $Proxy }
    Invoke-WebRequest @request

    $actual = (Get-FileHash -LiteralPath $PartFile -Algorithm SHA512).Hash.ToLowerInvariant()
    if ($actual -ne $Sha512.ToLowerInvariant()) {
        Remove-Item -LiteralPath $PartFile -Force
        Write-Error ("SHA-512 mismatch: expected {0}, got {1}" -f $Sha512, $actual)
        exit 2
    }

    $tmp = $TargetDir + '.tmp'
    if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::ExtractToDirectory($PartFile, $tmp)

    if (Test-Path -LiteralPath $TargetDir) { Remove-Item -LiteralPath $TargetDir -Recurse -Force }
    Move-Item -LiteralPath $tmp -Destination $TargetDir
    Remove-Item -LiteralPath $PartFile -Force
    exit 0
} catch {
    Write-Error $_.Exception.Message
    exit 1
}
