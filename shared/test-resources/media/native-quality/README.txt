The Android quality menu test reads local six-second H.264 video tracks with no audio.
The test writes a temporary HLS master and three media playlists, without declaring any selected track.
The voice switch test adds a separate synthetic 660 Hz stereo AAC rendition and repeats the
six-second clips with HLS discontinuities to preserve a position within a one-minute episode.
Regenerate the segments with FFmpeg using the resolution and color in each command.

ffmpeg -f lavfi -i color=c=blue:s=1280x720:r=5:d=6 -an -c:v libx264 -pix_fmt yuv420p -g 10 -bf 0 -map_metadata -1 -f mpegts track-720.mpegts
ffmpeg -f lavfi -i color=c=red:s=854x480:r=5:d=6 -an -c:v libx264 -pix_fmt yuv420p -g 10 -bf 0 -map_metadata -1 -f mpegts track-480.mpegts
ffmpeg -f lavfi -i color=c=green:s=640x360:r=5:d=6 -an -c:v libx264 -pix_fmt yuv420p -g 10 -bf 0 -map_metadata -1 -f mpegts track-360.mpegts
ffmpeg -f lavfi -i sine=frequency=660:sample_rate=44100:duration=6 -ac 2 -c:a aac -b:a 48k -map_metadata -1 -f mpegts dub-660.mpegts
