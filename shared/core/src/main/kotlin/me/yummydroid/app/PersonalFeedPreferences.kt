package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class FeedSection {
    Latest, Recommendations, Upcoming, Collections, Schedule, Library, History,
}

data class PersonalFeedPreferences(
    val order: List<FeedSection> = FeedSection.entries,
    val hidden: Set<FeedSection> = emptySet(),
    val onLaunch: Boolean = false,
) {
    val visible: List<FeedSection> get() = order.filterNot(hidden::contains)

    fun move(section: FeedSection, step: Int): PersonalFeedPreferences {
        val index = order.indexOf(section)
        val target = index + step
        if (index < 0 || target !in order.indices) return this
        return copy(order = order.toMutableList().apply { add(target, removeAt(index)) })
    }

    fun toggle(section: FeedSection): PersonalFeedPreferences = when {
        section in hidden -> copy(hidden = hidden - section)
        visible.size > 1 -> copy(hidden = hidden + section)
        else -> this
    }
}

abstract class PersonalFeedStore {
    protected data class Record(
        val order: String,
        val hidden: Set<String>,
        val onLaunch: Boolean,
    )

    protected abstract fun read(name: String): Record
    protected abstract fun write(name: String, record: Record)

    private fun key(viewer: Long?) = viewer?.let { "profile_$it" } ?: "guest"

    suspend fun openFeedOnLaunch(viewer: Long?): Boolean = withContext(Dispatchers.IO) { load(viewer).onLaunch }

    fun load(viewer: Long?): PersonalFeedPreferences {
        val saved = read(key(viewer))
        val entries = FeedSection.entries.associateBy { it.name }
        val savedOrder = saved.order.split(',')
        val savedHidden = saved.hidden
        val order = savedOrder.mapNotNull(entries::get)
        val hidden = savedHidden.mapNotNullTo(mutableSetOf(), entries::get)
        // If only retired rows were shown, keep the closest preview instead of enabling every source.
        if (hidden.size == entries.size) {
            if ("Episodes" in savedOrder && "Episodes" !in savedHidden) hidden.remove(FeedSection.Schedule)
            if ("Continue" in savedOrder && "Continue" !in savedHidden) hidden.remove(FeedSection.History)
        }
        return PersonalFeedPreferences(
            order = (order + FeedSection.entries).distinct(),
            hidden = if (hidden.size == entries.size) emptySet() else hidden,
            onLaunch = saved.onLaunch,
        )
    }

    fun save(viewer: Long?, preferences: PersonalFeedPreferences) {
        write(key(viewer), Record(
            order = preferences.order.joinToString(",") { it.name },
            hidden = preferences.hidden.mapTo(mutableSetOf()) { it.name },
            onLaunch = preferences.onLaunch,
        ))
    }
}
