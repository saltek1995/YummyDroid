# Generate synthetic video and silent audio for the Windows native playback tests.
# Run in the same PowerShell session as :desktop:test.
$ErrorActionPreference = 'Stop'
$ffmpeg = (Get-Command ffmpeg -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$vlc = Get-Item -LiteralPath "$env:ProgramFiles\VideoLAN\VLC\libvlc.dll"
if ($vlc.VersionInfo.FileMajorPart -ne 3) { throw 'The Windows client requires 64-bit VLC 3.' }

$folder = New-Item -Path "$PSScriptRoot\..\platforms\windows\build\nativePlayback" -ItemType Directory -Force
$split = New-Item -Path (Join-Path $folder.FullName 'split') -ItemType Directory -Force

function Write-SyntheticVideo {
    & $ffmpeg -v error -nostdin -y @args
    if ($LASTEXITCODE -ne 0) { throw "FFmpeg failed with exit code $LASTEXITCODE" }
}

Push-Location -LiteralPath $split.FullName
try {
    $small = 'testsrc2=size=320x180:rate=24:duration=6'
    $silent = 'anullsrc=r=48000:cl=stereo'
    $hls = @('-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod', '-hls_segment_type', 'fmp4')
    $video = @('-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-g', '48', '-sc_threshold', '0')
    Write-SyntheticVideo -f lavfi -i $small -an @video @hls -hls_fmp4_init_filename video-init.mp4 -hls_segment_filename 'video-%d.m4s' video.m3u8
    Write-SyntheticVideo -f lavfi -i $silent -t 6 -vn '-c:a' aac @hls -hls_fmp4_init_filename audio-init.mp4 -hls_segment_filename 'audio-%d.m4s' audio.m3u8
    Write-SyntheticVideo -f lavfi -i 'testsrc2=size=1280x720:rate=24:duration=8' -f lavfi -i $silent -t 8 @video '-c:a' aac -movflags +faststart movie.mp4
    Write-SyntheticVideo -f lavfi -i $small -an @video -f mpegts ..\pattern.ts
} finally {
    Pop-Location
}

$env:YUMMYDROID_TEST_VLC_CVH = $split.FullName
$env:YUMMYDROID_TEST_VLC_VIDEO = Join-Path $split.FullName 'movie.mp4'
$env:YUMMYDROID_TEST_VLC_HLS = Join-Path $folder.FullName 'pattern.ts'
