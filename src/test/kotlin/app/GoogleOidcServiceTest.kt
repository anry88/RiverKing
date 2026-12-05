package app

import db.AuthIdentities
import db.DB
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import service.FishingService
import support.testEnv
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleOidcServiceTest {
    private class FakeBackend(var user: GoogleOidcUser = GoogleOidcUser("google-sub-1", "a@example.com", true)) : GoogleOidcBackend {
        override suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String = "id-token"
        override suspend fun verifyIdToken(idToken: String, nonce: String, now: Instant): GoogleOidcUser = user
    }

    private val fishing = FishingService()
    private fun env(name: String) = testEnv("goidc-$name").copy(
        googleOidcClientId = "g-id", googleOidcClientSecret = "secret", googleOidcEnabled = true,
        publicBaseUrl = "https://example.test", devMode = false,
    )

    @Test
    fun `login creates one profile then reuses it replay rejected pkce nonce`() = runBlocking {
        val env = env("login"); DB.init(env)
        val service = GoogleOidcService(env, fishing, backend = FakeBackend())
        val started = service.start(null, "https://example.test/cb")
        assertTrue(started.authorizationUrl.contains("code_challenge_method=S256"))
        assertTrue(started.authorizationUrl.contains("nonce="))
        assertTrue(started.authorizationUrl.contains("scope=openid+email+profile") || started.authorizationUrl.contains("scope=openid%20email%20profile"))

        val first = service.handleCallback(stateFrom(started.authorizationUrl), "c", null, started.bindingCookieValue, "https://example.test/cb")
        val uid = assertNotNull(first.userId)
        val replay = service.handleCallback(stateFrom(started.authorizationUrl), "c", null, started.bindingCookieValue, "https://example.test/cb")
        assertNull(replay.userId); assertEquals("invalid_state", replay.error)

        val started2 = service.start(null, "https://example.test/cb")
        val second = service.handleCallback(stateFrom(started2.authorizationUrl), "c", null, started2.bindingCookieValue, "https://example.test/cb")
        assertEquals(uid, second.userId)
    }

    @Test
    fun `wrong browser binding rejected`() = runBlocking {
        val env = env("binding"); DB.init(env)
        val service = GoogleOidcService(env, fishing, backend = FakeBackend())
        val started = service.start(null, "https://example.test/cb")
        val r = service.handleCallback(stateFrom(started.authorizationUrl), "c", null, "nope", "https://example.test/cb")
        assertNull(r.userId); assertEquals("invalid_state", r.error)
    }

    @Test
    fun `provider cancel returns clear error`() = runBlocking {
        val env = env("cancel"); DB.init(env)
        val service = GoogleOidcService(env, fishing, backend = FakeBackend())
        val started = service.start(null, "https://example.test/cb")
        val r = service.handleCallback(stateFrom(started.authorizationUrl), null, "access_denied", started.bindingCookieValue, "https://example.test/cb")
        assertNull(r.userId); assertEquals("provider_denied", r.error)
    }

    @Test
    fun `existing android google identity opens same profile email match alone does not link`() = runBlocking {
        val env = env("android"); DB.init(env)
        val service = GoogleOidcService(env, fishing, backend = FakeBackend(GoogleOidcUser("android-sub", "shared@example.com", true)))
        // an Android profile with provider=google subject=android-sub
        val androidUid = transaction {
            val uid = fishing.createUser(language = "en")
            AuthIdentities.insert { it[AuthIdentities.userId] = uid; it[AuthIdentities.provider] = "google"; it[AuthIdentities.subject] = "android-sub"; it[AuthIdentities.email] = "shared@example.com"; it[AuthIdentities.emailVerified] = true }
            uid
        }
        val started = service.start(null, "https://example.test/cb")
        val r = service.handleCallback(stateFrom(started.authorizationUrl), "c", null, started.bindingCookieValue, "https://example.test/cb")
        assertEquals(androidUid, r.userId)

        // same email, different sub => NOT linked to androidUid
        val service2 = GoogleOidcService(env, fishing, backend = FakeBackend(GoogleOidcUser("other-sub", "shared@example.com", true)))
        val started2 = service2.start(null, "https://example.test/cb")
        val r2 = service2.handleCallback(stateFrom(started2.authorizationUrl), "c", null, started2.bindingCookieValue, "https://example.test/cb")
        val other = assertNotNull(r2.userId); assertTrue(other != androidUid)
        transaction {
            val cnt = AuthIdentities.selectAll().where { (AuthIdentities.provider eq "google") and (AuthIdentities.subject eq "other-sub") }.count()
            assertEquals(1L, cnt)
        }
    }

    private fun stateFrom(url: String): String = url.substringAfter('?').split('&').first { it.startsWith("state=") }.substringAfter('=')
}
