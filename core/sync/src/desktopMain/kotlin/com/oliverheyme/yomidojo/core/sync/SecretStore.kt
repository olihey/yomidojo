package com.oliverheyme.yomidojo.core.sync

import com.github.javakeyring.Keyring
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Desktop secret storage (PLAN.md §12a): the macOS Keychain via java-keyring, one entry per
 * [account] under one service name -- the desktop twin of Android's EncryptedSharedPreferences
 * stores. Where no keyring is reachable (e.g. a Linux dev box without a secret service), falls
 * back to an owner-only (0600) file in [fallbackDir], so the app still works there.
 */
class SecretStore(private val fallbackDir: File) {

    private val keyring: Keyring? = runCatching { Keyring.create() }.getOrNull()

    fun save(account: String, value: String) {
        val ring = keyring
        if (ring != null && runCatching { ring.setPassword(SERVICE, account, value) }.isSuccess) return
        val file = fallbackFile(account)
        file.parentFile.mkdirs()
        file.writeText(value)
        runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
    }

    fun load(account: String): String? {
        keyring?.let { ring -> runCatching { ring.getPassword(SERVICE, account) }.getOrNull()?.let { return it } }
        return fallbackFile(account).takeIf { it.isFile }?.readText()
    }

    fun clear(account: String) {
        keyring?.let { ring -> runCatching { ring.deletePassword(SERVICE, account) } }
        fallbackFile(account).delete()
    }

    private fun fallbackFile(account: String) = File(fallbackDir, "$account.secret")

    private companion object {
        const val SERVICE = "YomiDojo"
    }
}
