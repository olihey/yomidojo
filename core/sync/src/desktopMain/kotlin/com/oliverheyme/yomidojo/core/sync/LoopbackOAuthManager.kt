package com.oliverheyme.yomidojo.core.sync

import com.oliverheyme.yomidojo.core.domain.ioDispatcher
import com.oliverheyme.yomidojo.core.domain.nowEpochMillis
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Desktop OAuth 2.0 sign-in (PLAN.md §12a): the "installed app" flow from RFC 8252 -- open the
 * system browser, catch the redirect on a one-shot HTTP server bound to the loopback interface,
 * exchange the code with PKCE. The desktop twin of Android's AppAuthManager; tokens live in the
 * macOS Keychain ([SecretStore]) and refresh transparently in [accessToken].
 *
 * [redirectHost] matters per provider: Google's Desktop-app clients accept `127.0.0.1` with any
 * port; Microsoft public clients need `http://localhost` registered and then accept any port.
 */
open class LoopbackOAuthManager(
    private val clientId: String,
    private val clientSecret: String?,
    private val authorizationEndpoint: String,
    private val tokenEndpoint: String,
    private val scope: String,
    private val store: SecretStore,
    private val storeAccount: String,
    private val redirectHost: String = "127.0.0.1",
    private val extraAuthParams: Map<String, String> = emptyMap(),
    private val client: HttpClient = HttpClient(),
    /** Opens the consent page; the system browser by default (a seam for tests). */
    private val openBrowser: (URI) -> Unit = { Desktop.getDesktop().browse(it) },
) : OAuthTokenProvider {

    private val refreshLock = Mutex()

    val isConfigured: Boolean get() = clientId.isNotBlank()

    /** Runs the whole browser sign-in; returns once tokens are stored (or fails). */
    suspend fun signIn(): Result<Unit> = runCatching {
        check(isConfigured) { "OAuth client id is not set up" }
        val verifier = randomUrlSafe(64)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomUrlSafe(24)
        val codeResult = CompletableDeferred<Result<String>>()

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val redirectUri = "http://$redirectHost:${server.address.port}/"
        server.createContext("/") { exchange ->
            val params = parseQuery(exchange.requestURI.rawQuery)
            val result = when {
                params["state"] != state -> Result.failure(IllegalStateException("Sign-in state mismatch"))
                params["code"] != null -> Result.success(params.getValue("code"))
                else -> Result.failure(IllegalStateException(params["error_description"] ?: params["error"] ?: "Sign-in was cancelled"))
            }
            val page = if (result.isSuccess) "Signed in to YomiDojo. You can close this tab." else "Sign-in failed. You can close this tab."
            val bytes = "<html><body style=\"font-family:sans-serif\"><p>$page</p></body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            codeResult.complete(result)
        }
        server.start()
        try {
            val query = (mapOf(
                "client_id" to clientId,
                "response_type" to "code",
                "redirect_uri" to redirectUri,
                "scope" to scope,
                "state" to state,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
            ) + extraAuthParams).entries.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
            withContext(ioDispatcher) { openBrowser(URI("$authorizationEndpoint?$query")) }
            val code = withTimeout(SIGN_IN_TIMEOUT_MS) { codeResult.await() }.getOrThrow()
            val tokens = requestTokens(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to redirectUri,
                "code_verifier" to verifier,
            )
            saveTokens(tokens, previousRefreshToken = null)
        } finally {
            server.stop(0)
        }
    }

    override suspend fun accessToken(): String? = refreshLock.withLock {
        val stored = loadTokens() ?: return@withLock null
        if (stored.expiresAtMillis - EXPIRY_MARGIN_MS > nowEpochMillis()) return@withLock stored.accessToken
        val refreshToken = stored.refreshToken ?: return@withLock null
        runCatching {
            val fresh = requestTokens("grant_type" to "refresh_token", "refresh_token" to refreshToken)
            saveTokens(fresh, previousRefreshToken = refreshToken).accessToken
        }.getOrNull()
    }

    override fun isSignedIn(): Boolean = loadTokens() != null

    override fun signOut() = store.clear(storeAccount)

    private suspend fun requestTokens(vararg params: Pair<String, String>): TokenResponse {
        val response = client.submitForm(
            url = tokenEndpoint,
            formParameters = Parameters.build {
                params.forEach { (k, v) -> append(k, v) }
                append("client_id", clientId)
                clientSecret?.takeIf { it.isNotBlank() }?.let { append("client_secret", it) }
            },
        )
        val body = response.bodyAsText()
        check(response.status.isSuccess()) { "Token request failed (${response.status.value}): $body" }
        return json.decodeFromString<TokenResponse>(body)
    }

    private fun saveTokens(response: TokenResponse, previousRefreshToken: String?): StoredTokens {
        val tokens = StoredTokens(
            accessToken = response.access_token,
            // Refreshes may or may not rotate the refresh token; keep the old one if not.
            refreshToken = response.refresh_token ?: previousRefreshToken,
            expiresAtMillis = nowEpochMillis() + (response.expires_in ?: 3600L) * 1000,
        )
        store.save(storeAccount, json.encodeToString(tokens))
        return tokens
    }

    private fun loadTokens(): StoredTokens? =
        store.load(storeAccount)?.let { runCatching { json.decodeFromString<StoredTokens>(it) }.getOrNull() }

    @Serializable
    private data class TokenResponse(
        val access_token: String,
        val refresh_token: String? = null,
        val expires_in: Long? = null,
    )

    @Serializable
    private data class StoredTokens(val accessToken: String, val refreshToken: String?, val expiresAtMillis: Long)

    private companion object {
        const val SIGN_IN_TIMEOUT_MS = 5 * 60 * 1000L
        const val EXPIRY_MARGIN_MS = 60_000L
        val json = Json { ignoreUnknownKeys = true }
        val random = SecureRandom()

        fun randomUrlSafe(bytes: Int): String = base64Url(ByteArray(bytes).also { random.nextBytes(it) })
        fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
        fun parseQuery(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
    }
}

/** Google, same endpoints and combined Drive scopes as Android's GoogleAuthManager (PLAN.md §10).
 * Google's Desktop-app client (the one Android already uses) allows loopback redirects. */
class DesktopGoogleAuthManager(clientId: String, clientSecret: String?, store: SecretStore) : LoopbackOAuthManager(
    clientId = clientId,
    clientSecret = clientSecret,
    authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth",
    tokenEndpoint = "https://oauth2.googleapis.com/token",
    scope = "https://www.googleapis.com/auth/drive.appdata https://www.googleapis.com/auth/drive.readonly",
    store = store,
    storeAccount = "google_auth",
    extraAuthParams = mapOf("access_type" to "offline", "prompt" to "consent"),
)

/** Microsoft personal accounts, same as Android's MicrosoftAuthManager (PLAN.md §6.3). Needs
 * `http://localhost` added as a redirect URI on the Azure app registration. */
class DesktopMicrosoftAuthManager(clientId: String, store: SecretStore) : LoopbackOAuthManager(
    clientId = clientId,
    clientSecret = null,
    authorizationEndpoint = "https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize",
    tokenEndpoint = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token",
    scope = "Files.Read offline_access",
    store = store,
    storeAccount = "microsoft_auth",
    redirectHost = "localhost",
)
