#requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SdkDir,
    [Parameter(Mandatory)][string]$Source,
    [Parameter(Mandatory)][string]$OutputDir
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$vs = if (Test-Path -LiteralPath $vswhere -PathType Leaf) {
    & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
}
if (-not $vs) {
    throw 'Install Visual Studio Build Tools with Desktop development with C++ and the Windows SDK.'
}
Import-Module "$vs\Common7\Tools\Microsoft.VisualStudio.DevShell.dll"
Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64 -no_logo'

$native = Join-Path $SdkDir 'build\native'
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
& cl.exe /nologo /std:c++17 /EHsc /utf-8 /O2 /MT /LD "/I$native\include" $Source `
    "/Fo$OutputDir\WebPlayer.obj" "/Fe$OutputDir\YummyWebView.dll" `
    /link /MACHINE:X64 /INCREMENTAL:NO "/IMPLIB:$OutputDir\YummyWebView.lib" `
    "$native\x64\WebView2LoaderStatic.lib" ole32.lib user32.lib shlwapi.lib advapi32.lib `
    version.lib shell32.lib oleaut32.lib uuid.lib comctl32.lib
if ($LASTEXITCODE -ne 0) { throw "WebPlayer.cpp build failed with exit code $LASTEXITCODE." }
