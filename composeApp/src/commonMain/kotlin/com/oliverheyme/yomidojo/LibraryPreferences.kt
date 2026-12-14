package com.oliverheyme.yomidojo

import com.russhwolf.settings.Settings

/**
 * Persisted library view preferences (PLAN.md §2 — multiplatform-settings). Survives app
 * restarts. Enum values are stored by name and decoded defensively (fall back to the default
 * if a stored value is unknown, e.g. after a rename).
 */
class LibraryPreferences(private val settings: Settings) {

    var sort: SortMode
        get() = settings.getStringOrNull(KEY_SORT).toEnum(SortMode.NAME)
        set(value) = settings.putString(KEY_SORT, value.name)

    var ascending: Boolean
        get() = settings.getBoolean(KEY_ASC, true)
        set(value) = settings.putBoolean(KEY_ASC, value)

    /** Comma-separated filter names. Falls back to the old single-choice key (before 2026-12-14)
     * so an existing choice carries over; its "Show unread" (= hide fully read) has no exact
     * counterpart in the new set and is dropped. */
    var filters: Set<LibraryFilter>
        get() {
            val stored = settings.getStringOrNull(KEY_FILTERS)
                ?: return legacyFilter(settings.getStringOrNull(KEY_FILTER))?.let(::setOf) ?: emptySet()
            return stored.split(',').mapNotNull { name ->
                runCatching { enumValueOf<LibraryFilter>(name) }.getOrNull()
            }.toSet()
        }
        set(value) = settings.putString(KEY_FILTERS, value.joinToString(",") { it.name })

    private fun legacyFilter(name: String?): LibraryFilter? = when (name) {
        "SHOW_IN_PROGRESS" -> LibraryFilter.IN_PROGRESS
        "SHOW_FAVORITES" -> LibraryFilter.FAVORITES
        "SHOW_COMPLETED" -> LibraryFilter.COMPLETE_SERIES
        "HIDE_MATCHED" -> LibraryFilter.UNMATCHED
        else -> null
    }

    private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
        this?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private companion object {
        const val KEY_SORT = "library.sort"
        const val KEY_ASC = "library.ascending"
        const val KEY_FILTER = "library.filter"
        const val KEY_FILTERS = "library.filters"
    }
}
