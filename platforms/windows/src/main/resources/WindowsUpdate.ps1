# The app image has no standalone java.exe. Use the system shell after the JVM releases its files.
$ErrorActionPreference = 'Stop'

function Move-YummyDroidComponent([string]$Source, [string]$Destination) {
    $attributes = [IO.File]::GetAttributes($Source)
    if ($attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected link' }
    if ($attributes -band [IO.FileAttributes]::Directory) {
        [IO.Directory]::Move($Source, $Destination)
    } else {
        [IO.File]::Move($Source, $Destination)
    }
}

function Wait-YummyDroidStartup([Diagnostics.Process]$Child) {
    try {
        $deadline = [Diagnostics.Stopwatch]::StartNew()
        while ($deadline.Elapsed.TotalSeconds -lt 60) {
            if ($Child.WaitForExit(250)) {
                if ($Child.ExitCode -ne 0) { throw 'New application failed during startup' }
                # The user may close the window before the first poll.
                return $true
            }
            $Child.Refresh()
            if ($Child.MainWindowHandle -ne [IntPtr]::Zero) { return $true }
        }
        # A slow launch is inconclusive. Keep the backup and leave the running image alone.
        return $false
    } finally {
        $Child.Dispose()
    }
}

function Install-YummyDroidImage([string]$Stage, [scriptblock]$Restart) {
    $root = [IO.Directory]::GetParent($Stage).FullName
    $image = [IO.Path]::Combine($Stage, 'YummyDroid')
    $moves = [Collections.Generic.Stack[object]]::new()
    try {
        $backup = [IO.Directory]::CreateDirectory([IO.Path]::Combine($Stage, 'backup')).FullName
        # Take the launcher offline first. Expose it again only once all dependencies are in place.
        foreach ($name in @('YummyDroid.exe', 'app', 'runtime', 'vlc')) {
            $source = [IO.Path]::Combine($root, $name)
            $destination = [IO.Path]::Combine($backup, $name)
            Move-YummyDroidComponent $source $destination
            $moves.Push(@($destination, $source))
        }
        foreach ($name in @('app', 'runtime', 'vlc', 'YummyDroid.exe')) {
            $source = [IO.Path]::Combine($image, $name)
            $destination = [IO.Path]::Combine($root, $name)
            Move-YummyDroidComponent $source $destination
            $moves.Push(@($destination, $source))
        }
        $candidate = & $Restart $root
        if (-not (Wait-YummyDroidStartup $candidate)) { return }
    } catch {
        # If restoration itself fails, leave the backup on disk for recovery.
        while ($moves.Count) {
            $move = $moves.Pop()
            Move-YummyDroidComponent $move[0] $move[1]
        }
        $restored = & $Restart $root
        $restored.Dispose()
    }
    [IO.Directory]::Delete($Stage, $true)
}

function Start-YummyDroidUpdate {
    $stage = $env:YUMMYDROID_STAGE
    $owner = [Diagnostics.Process]::GetProcessById([int]$env:YUMMYDROID_PID)
    $null = $owner.Handle
    [IO.File]::WriteAllText([IO.Path]::Combine($stage, 'ready'), '')
    if (-not $owner.WaitForExit(120000)) {
        [IO.Directory]::Delete($stage, $true)
        return
    }
    Install-YummyDroidImage $stage {
        param($root)
        $start = [Diagnostics.ProcessStartInfo]::new([IO.Path]::Combine($root, 'YummyDroid.exe'))
        $start.WorkingDirectory = $root
        $start.UseShellExecute = $false
        [Diagnostics.Process]::Start($start)
    }
}
