package com.oliverheyme.yomidojo

/**
 * Lets the (Android-only) hardware volume keys drive the active reader without the
 * Activity needing a reference to the current Composable (PLAN.md §8.1). The reader
 * registers a handler while visible; `true` return means "consumed, don't adjust volume".
 */
object VolumeKeyBus {
    var onVolumeKey: ((down: Boolean) -> Boolean)? = null

    /** Desktop keyboard paging (PLAN.md §12a): `next` is always the next page in reading order,
     * whatever the direction -- for keys like Space/Page Down that have no left/right meaning.
     * Arrow keys go through [onVolumeKey] instead, which already maps physical sides. */
    var onPageKey: ((next: Boolean) -> Boolean)? = null
}
