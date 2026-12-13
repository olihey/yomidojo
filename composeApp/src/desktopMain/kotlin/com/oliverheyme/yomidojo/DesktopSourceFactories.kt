package com.oliverheyme.yomidojo

import com.oliverheyme.yomidojo.core.source.MangaSource
import com.oliverheyme.yomidojo.core.sync.OAuthTokenProvider
import com.oliverheyme.yomidojo.core.sync.SecretStore

/** Desktop [SmbSourceFactory] (PLAN.md §12a): the shared smbj source, password in the Keychain. */
class DesktopSmbSourceFactory(private val secrets: SecretStore) : SmbSourceFactory {
    override fun build(host: String, share: String, username: String, password: String): MangaSource =
        SmbMangaSource(host, share, username, password)
    override fun savePassword(password: String) = secrets.save(SMB_ACCOUNT, password)
    override fun loadPassword(): String? = secrets.load(SMB_ACCOUNT)
    override fun clearPassword() = secrets.clear(SMB_ACCOUNT)

    private companion object { const val SMB_ACCOUNT = "smb_password" }
}

/** Desktop [OneDriveSourceFactory]: the shared Graph source over the loopback Microsoft sign-in. */
class DesktopOneDriveSourceFactory(private val auth: OAuthTokenProvider) : OneDriveSourceFactory {
    override fun build(): MangaSource = OneDriveMangaSource(auth::accessToken)
    override fun isSignedIn(): Boolean = auth.isSignedIn()
    override fun signOut() = auth.signOut()
}

/** Desktop [GoogleDriveSourceFactory]: shares the Google sign-in with Drive sync, as on Android. */
class DesktopGoogleDriveSourceFactory(private val auth: OAuthTokenProvider) : GoogleDriveSourceFactory {
    override fun build(): MangaSource = GoogleDriveMangaSource(auth::accessToken)
    override fun isSignedIn(): Boolean = auth.isSignedIn()
    override fun signOut() = auth.signOut()
}
