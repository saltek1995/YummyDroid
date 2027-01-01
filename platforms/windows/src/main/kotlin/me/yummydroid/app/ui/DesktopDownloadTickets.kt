package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.yummydroid.app.DownloadPlanMember
import me.yummydroid.app.DownloadPlanResults
import me.yummydroid.app.DownloadPlanSlot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.matchesDownloadSource
import me.yummydroid.app.hasTicketQualityChoice

internal fun PreferredQuality.desktopStorageQuality(legacyName: Boolean): PreferredQuality =
    if (legacyName) PreferredQuality.Auto else this

internal data class DesktopDownloadTicket(
    val video: VideoVariant,
    val title: String,
    val createdAt: Long,
    val complete: Boolean = false,
    val quality: PreferredQuality = PreferredQuality.Auto,
    val pendingState: DownloadTaskState? = null,
    val legacyName: Boolean = false,
    val member: DownloadPlanMember? = null,
    val sourceKey: String = video.downloadSourceKey,
    val fixedFile: Boolean = quality.height == null && !video.hasTicketQualityChoice(),
) {
    val storageQuality get() = quality.desktopStorageQuality(legacyName)
    val mediaName get() = desktopMp4FileName(video, storageQuality)
    val canResume: Boolean
        get() {
            if (sourceKey == "unknown" && video.player.cleanVideoSourceLabel().isBlank()) return false
            val slot = member?.slot ?: return true
            return slot.episodeKey.removePrefix("index:") == video.downloadEpisodeKey &&
                slot.voiceKey == video.downloadPlanVoiceKey
        }

    fun canResumeAs(requested: VideoVariant, requestedQuality: PreferredQuality): Boolean =
        !complete && quality == requestedQuality && canResume && requested.matchesDownloadSource(video, sourceKey)

    fun sameMediaAs(other: DesktopDownloadTicket): Boolean =
        video.animeId == other.video.animeId && video.id == other.video.id && quality == other.quality &&
            video.playerId == other.video.playerId && sourceKey == other.sourceKey &&
            video.groupKey == other.video.groupKey && video.downloadEpisodeKey == other.video.downloadEpisodeKey
}

internal object DesktopDownloadLocks {
    // A replacement queue may scan the directory while its predecessor is
    // persisting a pause. Order these operations even across owner instances.
    private val directoryLocks = mutableMapOf<Path, WeakReference<Mutex>>()

    @Synchronized
    fun updatesFor(directory: File): Mutex {
        val key = directory.toPath().toAbsolutePath().normalize()
        directoryLocks[key]?.get()?.let { return it }
        directoryLocks.entries.removeIf { it.value.get() == null }
        return Mutex().also { directoryLocks[key] = WeakReference(it) }
    }
}

/** Blocking operations, serialized by the caller within each viewer's directory. */
internal object DesktopDownloadTickets {
    private const val PLAN_VERSION = 3
    private const val MAX_BYTES = 16 * 1024
    private const val MAX_PLAN_BYTES = 4 * 1024 * 1024
    private val safePlanId = Regex("[a-zA-Z0-9_-]{1,128}")
    private val planFileName = Regex("""YummyDroid-[1-9][0-9]{0,18}-${safePlanId.pattern}\.plan""")

    // Never serialize VideoVariant itself. It can contain signed URLs, previews and local paths.
    @Serializable
    private class StoredTicket(
        val version: Int,
        val animeId: Long,
        val id: Long,
        val playerId: Long,
        val player: String,
        val dubbing: String,
        val episode: String,
        val index: Int,
        val title: String,
        val createdAt: Long,
        val complete: Boolean,
        val quality: PreferredQuality = PreferredQuality.Auto,
        val pendingState: DownloadTaskState? = null,
        val qualityFile: Boolean = false,
        val member: DownloadPlanMember? = null,
        // An unnamed player is identified by its host. Never persist its signed URL.
        val sourceHost: String? = null,
        val fixedFile: Boolean = false,
    ) {
        init {
            require(version in 1..PLAN_VERSION && animeId > 0 && id > 0 && playerId >= 0 && index >= 0 && createdAt >= 0)
            require((version == PLAN_VERSION) == (member != null))
            if (member != null) require(member.valid())
            // Legacy tickets give no permission to restart the transfer on their own.
            require(pendingState == null || version >= 2 && !complete && pendingState.queueState.isUnfinished)
            require(!qualityFile || quality.height != null)
            require(!fixedFile || quality.height == null)
            if (sourceHost != null) require(player.cleanVideoSourceLabel().isBlank() && safeHost.matches(sourceHost))
            require(listOf(player, dubbing, episode, title).all { it == it.displayText() })
        }

        fun restore(): DesktopDownloadTicket {
            val video = VideoVariant(
                id = id, animeId = animeId, player = player, playerId = playerId, dubbing = dubbing,
                episode = episode, index = index, url = "", durationSeconds = null, views = 0,
            )
            return DesktopDownloadTicket(
                video, title, createdAt, complete, quality, pendingState, legacyName = quality.height != null && !qualityFile,
                member = member, sourceKey = sourceHost ?: video.downloadSourceKey, fixedFile = fixedFile,
            )
        }
    }

    private val safeHost = Regex("[a-z0-9.-]{1,253}")
    private val unsafeText = Regex(""":/|\s//|\\|^/|(?:token|signature|auth|key)=|\bbearer\s""", RegexOption.IGNORE_CASE)

    private fun String.displayText() = takeIf {
        length <= 1024 && none(Char::isISOControl) && !unsafeText.containsMatchIn(trimStart())
    }.orEmpty()

    private fun DownloadPlanSlot.valid() =
        episodeKey == episodeKey.displayText() && voiceKey == voiceKey.displayText()

    private fun DownloadPlanMember.valid() =
        planId.matches(safePlanId) && total <= 100_000 && slot.valid()

    private fun DownloadPlanResults.validFor(member: DownloadPlanMember, closed: Boolean): Boolean {
        val available = member.total - member.unavailable
        if (size !in 1..available || (closed && size != available)) return false
        return completed.all { it.valid() && it !in cancelled } && cancelled.all { it.valid() }
    }

    // Older versions saved explicit qualities beside an unsuffixed MP4. An interrupted
    // transfer must continue using its original checkpoint, including HLS and DASH parts.
    fun transferQuality(directory: File, video: VideoVariant, quality: PreferredQuality): PreferredQuality {
        if (quality.height == null) return quality
        val root = directory.toPath()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) ||
            !Files.notExists(root.resolve(desktopMp4FileName(video, quality) + ".info"), NOFOLLOW_LINKS)
        ) return quality
        val legacy = ticketFor(directory, desktopMp4FileName(video)) ?: return quality
        return if (legacy.canResumeAs(video, quality)) legacy.storageQuality else quality
    }

    fun ticketFor(directory: File, mediaName: String): DesktopDownloadTicket? {
        require(desktopRecordingName.matches(mediaName))
        val path = directory.toPath().resolve("$mediaName.info")
        return if (Files.isRegularFile(path, NOFOLLOW_LINKS)) decodeTicket(path) else null
    }

    fun canUseCheckpoint(directory: File, ticket: DesktopDownloadTicket): Boolean {
        val path = directory.toPath().resolve(ticket.mediaName + ".info")
        // Only a missing entry frees the slot. An unreadable or damaged one
        // must never be treated as permission to overwrite another transfer.
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return true
        } catch (_: IOException) {
            return false
        }
        if (!attributes.isRegularFile) return false
        val saved = decodeTicket(path) ?: return false
        return saved.sameMediaAs(ticket) && (saved.complete || saved.member == ticket.member)
    }

    fun save(directory: File, ticket: DesktopDownloadTicket) {
        val root = directory.toPath()
        val video = ticket.video
        val target = root.resolve(ticket.mediaName + ".info")
        val stored = StoredTicket(
            if (ticket.member == null) 2 else PLAN_VERSION,
            video.animeId, video.id, video.playerId, video.player.displayText(), video.dubbing.displayText(),
            video.episode.displayText(), video.index, ticket.title.displayText(), ticket.createdAt, ticket.complete, ticket.quality,
            ticket.pendingState.takeUnless { ticket.complete },
            qualityFile = ticket.storageQuality.height != null,
            member = ticket.member,
            sourceHost = ticket.sourceKey.takeIf { video.player.cleanVideoSourceLabel().isBlank() && it != "unknown" },
            fixedFile = ticket.fixedFile,
        )
        writeMetadata(target, Json.encodeToString(stored), MAX_BYTES)
    }

    // Keep released positions outside the media labels. Cancelling removes a
    // ticket and storage cleanup can remove a recording while siblings are paused.
    private fun resultPath(directory: File, animeId: Long, member: DownloadPlanMember): Path {
        require(member.valid() && animeId > 0)
        return directory.toPath().resolve("YummyDroid-$animeId-${member.planId}.plan")
    }

    // Older ledgers have just the two sets. Only a known terminal ledger is eligible for cleanup.
    @Serializable
    private class StoredResults(
        val completed: Set<DownloadPlanSlot> = emptySet(),
        val cancelled: Set<DownloadPlanSlot> = emptySet(),
        val closed: Boolean = false,
    )

    private fun Path.readResults(): StoredResults? {
        if (!Files.isDirectory(parent, NOFOLLOW_LINKS) || !Files.isRegularFile(this, NOFOLLOW_LINKS)) return null
        val bytes = readDesktopMetadata(MAX_PLAN_BYTES) ?: return null
        return try {
            Json.decodeFromString<StoredResults>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun results(directory: File, animeId: Long, member: DownloadPlanMember): DownloadPlanResults {
        val path = resultPath(directory, animeId, member)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return DownloadPlanResults()
        val saved = path.readResults() ?: throw IOException("Unreadable download plan results")
        val results = DownloadPlanResults(saved.completed, saved.cancelled)
        if (!results.validFor(member, saved.closed)) throw IOException("Invalid download plan results")
        return results
    }

    fun record(directory: File, ticket: DesktopDownloadTicket, state: DownloadTaskState) {
        val member = ticket.member ?: return
        val path = resultPath(directory, ticket.video.animeId, member)
        val previous = results(directory, ticket.video.animeId, member)
        val next = previous.record(member.slot, state)
        if (next === previous) return
        val stored = StoredResults(next.completed, next.cancelled, closed = next.size == member.total - member.unavailable)
        writeMetadata(path, Json.encodeToString(stored), MAX_PLAN_BYTES)
    }

    // Called under the viewer lock using the existing scan. Even one unreadable label
    // might belong to a released slot, so an incomplete inventory cannot prove retirement.
    fun pruneClosedPlans(directory: File, entries: Array<File>, tickets: Collection<DesktopDownloadTicket>) {
        val plans = entries.filter { it.name.endsWith(".plan") && it.name.matches(planFileName) }
        if (plans.isEmpty() || tickets.size != entries.count { it.name.isTicketName() }) return
        val pending = tickets.mapNotNullTo(mutableSetOf()) { ticket ->
            if (ticket.complete) null else ticket.member?.let { resultPath(directory, ticket.video.animeId, it) }
        }
        for (plan in plans) {
            val path = directory.toPath().resolve(plan.name)
            if (path !in pending) path.retireClosedPlan()
        }
    }

    private fun Path.retireClosedPlan() {
        try {
            val saved = readResults() ?: return
            if (saved.closed && (saved.completed.isNotEmpty() || saved.cancelled.isNotEmpty())) Files.deleteIfExists(this)
        } catch (_: IOException) {
            // A later scan can retry without losing the recording or its outcome.
        }
    }

    private fun writeMetadata(target: Path, text: String, limit: Int) {
        val root = target.parent
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        check(Files.isRegularFile(target, NOFOLLOW_LINKS) || Files.notExists(target, NOFOLLOW_LINKS))
        target.writeDesktopMetadata(text, limit, ".YummyDroid-")
    }

    // A media scan already has a listing. Use only its names, rooted at the
    // validated viewer directory, and isolate an unreadable ticket from its siblings.
    fun read(
        directory: File,
        entries: Array<File>? = null,
        beforeRead: () -> Unit = {},
        onIncomplete: () -> Unit = {},
    ): List<DesktopDownloadTicket> {
        val root = directory.toPath()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
        val names = entries?.asSequence()?.map { it.name } ?: directory.list()?.asSequence()
        if (names == null) {
            onIncomplete()
            return emptyList()
        }
        return names.filter { it.isTicketName() }
            .mapNotNull { name ->
                beforeRead()
                try {
                    readTicket(root.resolve(name), onIncomplete)
                } catch (_: IOException) {
                    onIncomplete()
                    null
                }
            }
            .sortedBy { it.createdAt }
            .toList()
    }

    private fun String.isTicketName() = startsWith("YummyDroid-") && endsWith(".mp4.info")

    private fun readTicket(path: Path, onIncomplete: () -> Unit): DesktopDownloadTicket? {
        if (!Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile) return null
        val ticket = decodeTicket(path)
        // A repaired ticket must still be discoverable by this viewer on refresh.
        if (ticket == null) onIncomplete()
        return ticket
    }

    private fun decodeTicket(path: Path): DesktopDownloadTicket? {
        val bytes = path.readDesktopMetadata(MAX_BYTES) ?: return null
        return try {
            val stored = Json.decodeFromString<StoredTicket>(bytes.decodeToString(throwOnInvalidSequence = true))
            stored.restore().takeIf { path.fileName.toString() == it.mediaName + ".info" }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun remove(directory: File, video: VideoVariant, storageQuality: PreferredQuality = PreferredQuality.Auto) {
        val root = directory.toPath()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return
        val target = root.resolve(desktopMp4FileName(video, storageQuality) + ".info")
        if (Files.isRegularFile(target, NOFOLLOW_LINKS)) Files.deleteIfExists(target)
    }
}
