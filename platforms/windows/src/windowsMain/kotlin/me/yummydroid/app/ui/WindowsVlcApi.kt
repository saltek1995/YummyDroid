package me.yummydroid.app.ui

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

internal fun windowsVlcDirectory(appPath: String?, programFiles: String?): File =
    if (appPath != null) File(File(appPath).parentFile, "vlc")
    else File(programFiles ?: "C:/Program Files", "VideoLAN/VLC")

internal val windowsVlcApi: WindowsVlcApi by lazy {
    val directory = windowsVlcDirectory(System.getProperty("jpackage.app-path"), System.getenv("ProgramFiles"))
    val dll = directory.resolve("libvlc.dll")
    check(dll.isFile && directory.resolve("libvlccore.dll").isFile &&
        directory.resolve("plugins/audio_output/libdirectsound_plugin.dll").isFile)
    val options = mapOf(
        Library.OPTION_STRING_ENCODING to "UTF-8",
        // LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS
        Library.OPTION_OPEN_FLAGS to 0x1100,
    )
    Native.load(dll.absolutePath, WindowsVlcApi::class.java, options).also {
        check(it.libvlc_get_version().startsWith("3."))
    }
}

/** LibVLC 3.x, Windows x64. Keep the callback objects alive until the player has been released. */
internal interface WindowsVlcApi : Library {
    fun interface Format : Callback {
        fun invoke(opaque: Pointer, chroma: Pointer, width: Pointer, height: Pointer, pitches: Pointer, lines: Pointer): Int
    }
    fun interface Cleanup : Callback { fun invoke(opaque: Pointer) }
    fun interface Lock : Callback { fun invoke(opaque: Pointer, planes: Pointer): Pointer }
    fun interface Display : Callback { fun invoke(opaque: Pointer, picture: Pointer) }
    fun interface Event : Callback { fun invoke(event: Pointer, data: Pointer?) }

    fun libvlc_get_version(): String
    fun libvlc_new(argc: Int, argv: Array<String>): Pointer?
    fun libvlc_release(instance: Pointer)
    fun libvlc_media_new_location(instance: Pointer, location: String): Pointer?
    fun libvlc_media_new_path(instance: Pointer, path: String): Pointer?
    fun libvlc_media_add_option(media: Pointer, option: String)
    fun libvlc_media_release(media: Pointer)
    fun libvlc_media_player_new_from_media(media: Pointer): Pointer?
    fun libvlc_media_player_add_slave(player: Pointer, type: Int, uri: String, select: Byte): Int
    fun libvlc_media_player_play(player: Pointer): Int
    fun libvlc_media_player_can_pause(player: Pointer): Int
    fun libvlc_media_player_set_pause(player: Pointer, paused: Int)
    fun libvlc_media_player_next_frame(player: Pointer)
    fun libvlc_media_player_stop(player: Pointer)
    fun libvlc_media_player_release(player: Pointer)
    fun libvlc_media_player_event_manager(player: Pointer): Pointer
    fun libvlc_event_attach(manager: Pointer, type: Int, callback: Event, data: Pointer?): Int
    fun libvlc_event_detach(manager: Pointer, type: Int, callback: Event, data: Pointer?)
    fun libvlc_media_player_get_state(player: Pointer): Int
    fun libvlc_media_player_get_time(player: Pointer): Long
    fun libvlc_media_player_get_length(player: Pointer): Long
    fun libvlc_media_player_is_seekable(player: Pointer): Int
    fun libvlc_media_player_set_time(player: Pointer, time: Long)
    fun libvlc_media_player_set_rate(player: Pointer, rate: Float): Int
    fun libvlc_audio_get_volume(player: Pointer): Int
    fun libvlc_audio_set_volume(player: Pointer, volume: Int): Int
    fun libvlc_video_get_size(player: Pointer, index: Int, width: IntArray, height: IntArray): Int
    fun libvlc_video_get_spu_description(player: Pointer): Pointer?
    fun libvlc_track_description_list_release(tracks: Pointer)
    fun libvlc_video_get_spu(player: Pointer): Int
    fun libvlc_video_set_spu(player: Pointer, id: Int): Int
    fun libvlc_video_set_spu_delay(player: Pointer, microseconds: Long): Int
    fun libvlc_video_set_callbacks(player: Pointer, lock: Lock, unlock: Pointer?, display: Display, opaque: Pointer?)
    fun libvlc_video_set_format_callbacks(player: Pointer, format: Format, cleanup: Cleanup)
}
