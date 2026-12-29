#requires -Version 5.1
param([Parameter(Mandatory)][string]$RuntimeBin)

$ErrorActionPreference = 'Stop'
$dlls = @('msvcp140.dll', 'vcruntime140.dll', 'vcruntime140_1.dll')

function Test-WindowsCrt {
    param([string]$Directory)
    foreach ($dll in $dlls) {
        $path = Join-Path $Directory $dll
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $false }
        $info = [System.Diagnostics.FileVersionInfo]::GetVersionInfo($path)
        if ([version]::new($info.FileMajorPart, $info.FileMinorPart) -lt [version]'14.44') { return $false }
    }
    return $true
}

# The JVM loads its local CRT before libheif. Only return files when that CRT needs replacing.
if (Test-WindowsCrt $RuntimeBin) { return }
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
if (Test-Path -LiteralPath $vswhere -PathType Leaf) {
    $candidates = & $vswhere -all -products '*' -find 'VC\Redist\MSVC\*\x64\Microsoft.VC*.CRT\msvcp140.dll' |
        Get-Item | Sort-Object { [version]$_.VersionInfo.FileVersion } -Descending
    foreach ($candidate in $candidates) {
        if (Test-WindowsCrt $candidate.DirectoryName) {
            foreach ($dll in $dlls) { Join-Path $candidate.DirectoryName $dll }
            return
        }
    }
}
throw 'Windows AVIF support requires a JDK with the x64 MSVC 14.44+ runtime or Visual Studio C++ Build Tools with its x64 Redist files.'
