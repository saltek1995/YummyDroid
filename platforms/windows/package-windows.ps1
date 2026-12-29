#requires -Version 5.1
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [switch]$Offline,
    [string]$VlcHome = "$env:ProgramFiles\VideoLAN\VLC",
    [string]$JdkHome = "$env:ProgramFiles\Java\jdk-21"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$jpackage = Join-Path $JdkHome 'bin\jpackage.exe'
if (-not (Test-Path -LiteralPath $jpackage -PathType Leaf)) {
    throw "Cannot find $jpackage. Use -JdkHome to select a JDK 21 installation."
}
$vlc = Get-Item -LiteralPath (Join-Path $VlcHome 'libvlc.dll')
if ($vlc.VersionInfo.FileMajorPart -ne 3) { throw 'LibVLC 3.x x64 is required. Set -VlcHome.' }
$runId = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
$staging = "platforms\windows\build\packaged\$runId"
$outputDir = Join-Path $repoRoot $staging
$imageDir = Join-Path $outputDir 'YummyDroid'
New-Item -ItemType Directory -Path $outputDir | Out-Null
Write-Host "Packaging in $outputDir"

function Invoke-PackagingStep {
    param([string]$Name, [string]$Executable, [string[]]$Arguments, [string]$WorkingDirectory = $repoRoot)

    Write-Host "Running $Name..."
    $log = Join-Path $outputDir "$Name.log"
    $commandLine = ($Arguments | ForEach-Object {
        if ($_ -match '\s') { '"' + $_ + '"' } else { $_ }
    }) -join ' '
    $start = [System.Diagnostics.ProcessStartInfo]::new($Executable, $commandLine)
    $start.WorkingDirectory = $WorkingDirectory
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.WindowStyle = 'Hidden'
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        [System.IO.File]::WriteAllText($log, $stdout.Result + [Environment]::NewLine + $stderr.Result)
        if ($process.ExitCode -ne 0) {
            throw "$Name failed with exit code $($process.ExitCode). See $log"
        }
    } finally {
        $process.Dispose()
    }
}

function New-LauncherIcon {
    param([string]$Source, [string]$Destination)

    Add-Type -AssemblyName System.Drawing
    $sizes = @(16, 24, 32, 48, 64, 128, 256)
    $writer = [System.IO.BinaryWriter]::new([System.IO.File]::Open($Destination, 'CreateNew'))
    $sourceImage = $null
    try {
        $sourceImage = [System.Drawing.Image]::FromFile($Source)
        # ICO directory followed by PNG frames with their original alpha channel.
        $writer.Write([byte[]]@(0, 0, 1, 0))
        $writer.Write([uint16]$sizes.Count)
        $offset = 6 + 16 * $sizes.Count
        foreach ($size in $sizes) {
            $bitmap = [System.Drawing.Bitmap]::new($sourceImage, $size, $size)
            $png = [System.IO.MemoryStream]::new()
            try {
                $bitmap.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
                $edge = $size % 256
                $writer.Write([byte[]]@($edge, $edge, 0, 0, 1, 0, 32, 0))
                $writer.Write([uint32]$png.Length)
                $writer.Write([uint32]$offset)
                $nextEntry = $writer.BaseStream.Position
                $writer.BaseStream.Position = $offset
                $writer.Write($png.ToArray())
                $offset = $writer.BaseStream.Position
                $writer.BaseStream.Position = $nextEntry
            } finally {
                $png.Dispose()
                $bitmap.Dispose()
            }
        }
    } finally {
        $writer.Dispose()
        if ($sourceImage) { $sourceImage.Dispose() }
    }
}

if (-not $SkipBuild) {
    $gradleArgs = @('/d', '/c', 'gradlew.bat', '-PdesktopOnly', ':desktop:prepareWindowsLibs')
    if ($Offline) { $gradleArgs += '--offline' }
    Invoke-PackagingStep 'gradle' $env:ComSpec $gradleArgs
}
$lib = 'platforms\windows\build\windows-libs'
foreach ($file in @('desktop.jar', 'YummyWebView.dll', 'WebView2-LICENSE.txt', 'WebView2-NOTICE.txt')) {
    if (-not (Test-Path -LiteralPath (Join-Path $repoRoot "$lib\$file") -PathType Leaf)) {
        throw "Missing $file. Run :desktop:prepareWindowsLibs or omit -SkipBuild."
    }
}

# Keep Compose JVM classes intact.

New-LauncherIcon -Source (Join-Path $repoRoot 'shared\resources\drawable-nodpi\app_logo_foreground.png') `
    -Destination (Join-Path $outputDir 'YummyDroid.ico')
$modules = @(
    'java.desktop', 'java.logging', 'java.management', 'java.naming', 'java.net.http', 'jdk.httpserver',
    'java.prefs', 'java.security.jgss', 'java.sql', 'java.xml', 'jdk.accessibility',
    'jdk.charsets', 'jdk.crypto.ec', 'jdk.crypto.mscapi', 'jdk.localedata', 'jdk.management',
    'jdk.unsupported', 'jdk.unsupported.desktop', 'jdk.zipfs'
)
$properties = Get-Content -LiteralPath (Join-Path $repoRoot 'gradle.properties') -Raw | ConvertFrom-StringData
$appVersion = $properties.clientVersion
if ($appVersion -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid clientVersion in gradle.properties' }
Invoke-PackagingStep 'jpackage' $jpackage @(
    '--type', 'app-image', '--name', 'YummyDroid', '--dest', $staging,
    '--input', $lib, '--main-jar', 'desktop.jar',
    '--app-version', $appVersion,
    '--main-class', 'me.yummydroid.app.ui.DesktopMainKt',
    '--jlink-options', '--strip-native-commands --strip-debug --no-man-pages --no-header-files --include-locales=en,ru,uk,ja',
    '--add-modules', ($modules -join ','), '--icon', "$staging\YummyDroid.ico"
)

$runtimeBin = Join-Path $imageDir 'runtime\bin'
& "$PSScriptRoot\windows-crt.ps1" -RuntimeBin $runtimeBin | ForEach-Object {
    Copy-Item -LiteralPath $_ -Destination $runtimeBin -Force
}
$vlcRuntime = New-Item -ItemType Directory -Path (Join-Path $imageDir 'vlc')
foreach ($component in @('libvlc.dll', 'libvlccore.dll', 'COPYING.txt', 'AUTHORS.txt', 'plugins')) {
    Copy-Item -LiteralPath (Join-Path $VlcHome $component) -Destination $vlcRuntime.FullName -Recurse
}
foreach ($file in @('YummyDroid.exe', 'app\desktop.jar', 'app\client-data.jar', 'runtime\bin\server\jvm.dll',
                    'app\YummyWebView.dll', 'app\WebView2-LICENSE.txt', 'app\WebView2-NOTICE.txt',
                    'app\client-player.jar', 'app\libheif.dll', 'vlc\libvlc.dll', 'vlc\libvlccore.dll', 'vlc\plugins\video_output\libvmem_plugin.dll')) {
    if (-not (Test-Path -LiteralPath (Join-Path $imageDir $file) -PathType Leaf)) {
        throw "Missing file in app image: $file"
    }
}
foreach ($unwanted in @('app\classes.jar', 'app\skiko-awt-runtime-all-*.jar', 'app\material-icons-extended-desktop-*.jar', 'player\coreclr.dll')) {
    if (Test-Path -Path (Join-Path $imageDir $unwanted)) {
        throw "Unexpected runtime or full icon library in package: $unwanted"
    }
}
Write-Host 'Creating ZIP...'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $outputDir 'YummyDroid.zip'
[System.IO.Compression.ZipFile]::CreateFromDirectory(
    $imageDir, $zip, [System.IO.Compression.CompressionLevel]::Optimal, $true
)
Write-Host "Application: $imageDir\YummyDroid.exe"
Write-Host "Archive: $zip"
