package com.oliverheyme.yomidojo.core.sync

/**
 * The platform-neutral face of an OAuth sign-in (PLAN.md §10, §12a): AppAuth on Android, a
 * browser + loopback-redirect flow on desktop. Everything that only needs a token -- the Drive
 * sync backend, the OneDrive and Google Drive sources -- depends on this, not on either flow.
 */
interface OAuthTokenProvider {
    /** A valid access token, refreshed when needed. Null if signed out or the refresh failed. */
    suspend fun accessToken(): String?
    fun isSignedIn(): Boolean
    fun signOut()
}
