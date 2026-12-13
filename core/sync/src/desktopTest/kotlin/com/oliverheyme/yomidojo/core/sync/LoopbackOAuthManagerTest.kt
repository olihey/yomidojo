package com.oliverheyme.yomidojo.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The desktop loopback sign-in (PLAN.md §12a) end to end, with a scripted token endpoint and a
 * fake "browser" that follows the redirect the way the real one would. */
class LoopbackOAuthManagerTest {

    private val forms = mutableListOf<Map<String, String>>()
    private var nextAccess = 1

    private val tokenEndpoint = HttpClient(MockEngine { request ->
        val form = (request.body as FormDataContent).formData
        forms += form.names().associateWith { form[it]!! }
        val body = """{"access_token":"access-${nextAccess++}","refresh_token":"refresh-1","expires_in":${if (forms.size == 1) 0 else 3600}}"""
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    })

    /** Plays the user approving consent: hit redirect_uri with a code and the same state. */
    private fun approvingBrowser(uri: URI) {
        val params = uri.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        thread {
            val callback = URI("${params["redirect_uri"]}?code=the-code&state=${params["state"]}").toURL()
            (callback.openConnection() as HttpURLConnection).run { responseCode; disconnect() }
        }
    }

    private fun manager(store: SecretStore) = LoopbackOAuthManager(
        clientId = "client", clientSecret = "secret",
        authorizationEndpoint = "https://auth.example/authorize", tokenEndpoint = "https://auth.example/token",
        scope = "scope", store = store, storeAccount = "test_auth",
        client = tokenEndpoint, openBrowser = ::approvingBrowser,
    )

    @Test
    fun signInExchangesCodeWithPkceAndRefreshesWhenExpired() = runBlocking {
        val store = SecretStore(Files.createTempDirectory("secrets").toFile())
        val auth = manager(store)
        try {
            assertFalse(auth.isSignedIn())
            assertTrue(auth.signIn().isSuccess)
            assertTrue(auth.isSignedIn())

            val exchange = forms.single()
            assertEquals("authorization_code", exchange["grant_type"])
            assertEquals("the-code", exchange["code"])
            assertEquals("secret", exchange["client_secret"])
            assertTrue(exchange.getValue("code_verifier").length >= 43)
            assertTrue(exchange.getValue("redirect_uri").startsWith("http://127.0.0.1:"))

            // First token was issued already expired, so this refreshes.
            assertEquals("access-2", auth.accessToken())
            assertEquals("refresh_token", forms.last()["grant_type"])
            assertEquals("refresh-1", forms.last()["refresh_token"])
            // Still valid now: no further request.
            assertEquals("access-2", auth.accessToken())
            assertEquals(2, forms.size)
        } finally {
            auth.signOut()
        }
        assertFalse(auth.isSignedIn())
    }
}
