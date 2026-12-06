package app

import db.DB
import db.Users
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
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

class TelegramOidcServiceTest {
    private class FakeBackend(var user: TelegramOidcUser = TelegramOidcUser(777001, "Mini", "App", "mini")) :
        TelegramOidcBackend {
        override suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String = "id-token"
        override suspend fun verifyIdToken(idToken: String, now: Instant): TelegramOidcUser = user
    }

    private val fishing = FishingService()

    private fun env(name: String) = testEnv("oidc-$name").copy(
        telegramOidcClientId = "bot-id",
        telegramOidcClientSecret = "secret",
        telegramOidcEnabled = true,
        botName = "river_king_bot",
        publicBaseUrl = "https://example.test",
        devMode = false,
    )

    @Test
    fun `login creates profile then reuses it on repeat`() = runBlocking {
        val env = env("login"); DB.init(env)
        val service = TelegramOidcService(env, fishing, backend = FakeBackend())
        val started = service.start(TelegramOidcService.Kind.LOGIN, null, null, "https://example.test/cb")
        assertTrue(started.authorizationUrl.contains("code_challenge_method=S256"))
        assertTrue(started.authorizationUrl.contains("response_type=code"))
        assertTrue(started.authorizationUrl.contains("client_id=bot-id"))
        assertTrue(started.authorizationUrl.contains("nonce="))

        val first = service.handleCallback(stateFrom(started.authorizationUrl), "code1", null, started.bindingCookieValue, "https://example.test/cb", null)
        val uid = assertNotNull(first.userId)
        assertEquals(TelegramOidcService.Kind.LOGIN, first.kind)
        transaction { assertEquals(1, Users.selectAll().where { Users.tgId eq 777001L }.count().toInt()) }

        val replay = service.handleCallback(stateFrom(started.authorizationUrl), "code1", null, started.bindingCookieValue, "https://example.test/cb", null)
        assertNull(replay.userId); assertEquals("invalid_state", replay.error)

        val started2 = service.start(TelegramOidcService.Kind.LOGIN, null, null, "https://example.test/cb")
        val second = service.handleCallback(stateFrom(started2.authorizationUrl), "code2", null, started2.bindingCookieValue, "https://example.test/cb", null)
        assertEquals(uid, second.userId)
    }

    @Test
    fun `wrong browser binding is rejected`() = runBlocking {
        val env = env("binding"); DB.init(env)
        val service = TelegramOidcService(env, fishing, backend = FakeBackend())
        val started = service.start(TelegramOidcService.Kind.LOGIN, null, null, "https://example.test/cb")
        val result = service.handleCallback(stateFrom(started.authorizationUrl), "code", null, "not-the-binding", "https://example.test/cb", null)
        assertNull(result.userId); assertEquals("invalid_state", result.error)
    }

    @Test
    fun `link binds verified telegram id and detects conflict without merging`() = runBlocking {
        val env = env("conflict"); DB.init(env)
        val service = TelegramOidcService(env, fishing, backend = FakeBackend())
        val otherUserId = transaction { fishing.ensureUserByTgId(tgId = 777001) }
        val siteUserId = transaction { fishing.createUser(language = "en") }

        val started = service.start(TelegramOidcService.Kind.LINK, siteUserId, null, "https://example.test/cb")
        val result = service.handleCallback(stateFrom(started.authorizationUrl), "code", null, started.bindingCookieValue, "https://example.test/cb", siteUserId)
        assertNull(result.userId); assertEquals("telegram_already_bound", result.error); assertEquals(otherUserId, result.conflictUserId)
        transaction { assertNull(Users.selectAll().where { Users.id eq org.jetbrains.exposed.dao.id.EntityID(siteUserId, Users) }.single()[Users.tgId]) }
    }

    @Test
    fun `link callback must match initiating browser profile`() = runBlocking {
        val env = env("bindprofile"); DB.init(env)
        val service = TelegramOidcService(env, fishing, backend = FakeBackend())
        val siteUserId = transaction { fishing.createUser(language = "en") }
        val started = service.start(TelegramOidcService.Kind.LINK, siteUserId, null, "https://example.test/cb")
        val result = service.handleCallback(stateFrom(started.authorizationUrl), "code", null, started.bindingCookieValue, "https://example.test/cb", 999999)
        assertNull(result.userId); assertEquals("invalid_binding", result.error)
    }

    @Test
    fun `successful link attaches telegram and keeps progress profile`() = runBlocking {
        val env = env("linkok"); DB.init(env)
        val service = TelegramOidcService(env, fishing, backend = FakeBackend())
        val siteUserId = transaction { fishing.createUser(language = "en") }
        val started = service.start(TelegramOidcService.Kind.LINK, siteUserId, null, "https://example.test/cb")
        val result = service.handleCallback(stateFrom(started.authorizationUrl), "code", null, started.bindingCookieValue, "https://example.test/cb", siteUserId)
        assertEquals(siteUserId, result.userId)
        transaction { assertEquals(777001L, Users.selectAll().where { Users.id eq org.jetbrains.exposed.dao.id.EntityID(siteUserId, Users) }.single()[Users.tgId]) }
    }

    private fun stateFrom(authorizationUrl: String): String {
        val query = authorizationUrl.substringAfter('?')
        return query.split('&').first { it.startsWith("state=") }.substringAfter('=')
    }
}
