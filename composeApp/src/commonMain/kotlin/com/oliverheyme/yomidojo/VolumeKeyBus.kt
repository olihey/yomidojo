package com.oliverheyme.yomidojo

/**
 * Lets the (Android-only) hardware volume keys drive the active reader without the
 * Activity needing a reference to the current Composable (PLAN.md §8.1). The reader
 * registers a handler while visible; `true` return means "consumed, don't adjust volume".
 */
object VolumeKeyBus {
    /** The reader that owns the keys. During an in-reader chapter switch the outgoing and the
     * incoming reader are both on screen for the cross-fade, and the outgoing one can recompose
     * and re-run its effects after the new one registered -- stealing the keys and then clearing
     * them when it goes away. Only the owner (the newest reader) may install handlers. */
    var owner: Any? = null
    var onVolumeKey: ((down: Boolean) -> Boolean)? = null

    /** Desktop keyboard paging (PLAN.md §12a): `next` is always the next page in reading order,
     * whatever the direction -- for keys like Space/Page Down that have no left/right meaning.
     * Arrow keys go through [onVolumeKey] instead, which already maps physical sides. */
    var onPageKey: ((next: Boolean) -> Boolean)? = null

    /** Desktop reader shortcuts that aren't paging (PLAN.md §12a): set by [ReaderScreen] while
     * a chapter is open, null otherwise -- so keys like Space or F still type normally in a text
     * field anywhere else in the app. */
    var onReaderCommand: ((ReaderCommand) -> Boolean)? = null

    /** First/last page (Home/End). Set by whichever reader mode is showing. */
    var onJumpKey: ((toEnd: Boolean) -> Boolean)? = null
}

enum class ReaderCommand { TOGGLE_OVERLAY, CLOSE, FIRST_PAGE, LAST_PAGE }

/** Which reader composition this is, compared against [VolumeKeyBus.owner]. */
val LocalReaderKeyOwner = androidx.compose.runtime.staticCompositionLocalOf<Any> { Any() }
