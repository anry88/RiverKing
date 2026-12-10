package app

import db.BrowserSessions
import db.DB
import db.TelegramOidcStates
import db.Users
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import service.FishingService
import support.AndroidReleaseFixture
import support.testEnv
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserSessionRoutesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val origin = "https://riverking.example"

    @Serializable
    private data class AuthResponse(val accessToken: String, val user: AuthUser)

    @Serializable
    private data class AuthUser(val id: Long)

    @Serializable
    private data class SessionResponse(
        val authenticated: Boolean,
        val user: AuthUser? = null,
        val csrfToken: String? = null,
        val idleExpiresAt: Long? = null,
        val expiresAt: Long? = null,
    )

    @Test
    fun `browser cookie authenticates game api with origin and csrf but not bearer flows`() = testApplication {
        val env = browserTestEnv("browser-session-basic")
        application { installModule(env) }
        val userId = registerAndroidUser("browser.one")

        val created = BrowserSessionService(env).create(userId, "test-agent")
        val cookie = "${env.browserSessionCookieName}=${created.cookieToken}"

        val session = client.get("/api/browser/session") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.OK, session.status)
        val sessionBody = json.decodeFromString<SessionResponse>(session.bodyAsText())
        assertTrue(sessionBody.authenticated)
        assertEquals(userId, sessionBody.user?.id)
        assertEquals(created.csrfToken, sessionBody.csrfToken)
        assertTrue((sessionBody.expiresAt ?: 0) > Instant.now().epochSecond)

        val me = client.get("/api/me") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.OK, me.status)

        // A browser session is not an Android/Mini App bearer token.
        val asBearer = client.get("/api/me") {
            bearerAuth(created.cookieToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.Unauthorized, asBearer.status)

        // State-changing calls need the per-session CSRF token and own Origin.
        val noCsrf = client.post("/api/nickname") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"Browser Angler"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, noCsrf.status)

        val foreignOrigin = client.post("/api/nickname") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://evil.example")
            header(BROWSER_CSRF_HEADER, created.csrfToken)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"Browser Angler"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, foreignOrigin.status)

        val accepted = client.post("/api/nickname") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, origin)
            header(BROWSER_CSRF_HEADER, created.csrfToken)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"Browser Angler"}""")
        }
        assertEquals(HttpStatusCode.OK, accepted.status)

        // Cookie attributes: host-only (no Domain), HttpOnly, Secure on HTTPS, SameSite=Lax.
        val cookieValue = browserSessionCookie(env, "token-value", 600)
        assertEquals("rksid", cookieValue.name)
        assertTrue(cookieValue.httpOnly)
        assertTrue(cookieValue.secure)
        assertEquals("/", cookieValue.path)
        assertNull(cookieValue.domain)
        assertEquals("Lax", cookieValue.extensions["SameSite"])
        assertEquals(600, cookieValue.maxAge)
    }

    @Test
    fun `rotation revocation and expiry invalidate the old browser session`() = testApplication {
        val env = browserTestEnv("browser-session-lifecycle")
        application { installModule(env) }
        val userId = registerAndroidUser("browser.two")
        val service = BrowserSessionService(env)

        val first = service.create(userId)
        val firstCookie = "${env.browserSessionCookieName}=${first.cookieToken}"
        // Several tabs share one cookie and stay authenticated.
        repeat(2) {
            val me = client.get("/api/me") { header(HttpHeaders.Cookie, firstCookie) }
            assertEquals(HttpStatusCode.OK, me.status)
        }

        val rotated = service.rotate(first.cookieToken, userId)
        val oldAfterRotation = client.get("/api/me") { header(HttpHeaders.Cookie, firstCookie) }
        assertEquals(HttpStatusCode.Unauthorized, oldAfterRotation.status)
        val rotatedCookie = "${env.browserSessionCookieName}=${rotated.cookieToken}"
        assertEquals(HttpStatusCode.OK, client.get("/api/me") { header(HttpHeaders.Cookie, rotatedCookie) }.status)

        // Idle deadline passed: session is gone even though absolute time remains.
        expireSessions(userId, idle = Instant.now().minusSeconds(5))
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me") { header(HttpHeaders.Cookie, rotatedCookie) }.status)

        // Absolute deadline passed while idle deadline is still in the future.
        val third = service.create(userId)
        val thirdCookie = "${env.browserSessionCookieName}=${third.cookieToken}"
        expireSessions(userId, absolute = Instant.now().minusSeconds(5))
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me") { header(HttpHeaders.Cookie, thirdCookie) }.status)

        // Explicit logout revokes immediately and clears the cookie.
        val fourth = service.create(userId)
        val fourthCookie = "${env.browserSessionCookieName}=${fourth.cookieToken}"
        val logout = client.post("/api/browser/logout") {
            header(HttpHeaders.Cookie, fourthCookie)
            header(HttpHeaders.Origin, origin)
            header(BROWSER_CSRF_HEADER, fourth.csrfToken)
        }
        assertEquals(HttpStatusCode.NoContent, logout.status)
        val cleared = logout.headers.getAll(HttpHeaders.SetCookie).orEmpty()
        assertTrue(cleared.any { it.startsWith("rksid=;") && it.contains("Expires=Thu, 01 Jan 1970") })
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me") { header(HttpHeaders.Cookie, fourthCookie) }.status)

        // Logout-all revokes every parallel browser session of the profile.
        val fifth = service.create(userId)
        val sixth = service.create(userId)
        val logoutAll = client.post("/api/browser/logout-all") {
            header(HttpHeaders.Cookie, "${env.browserSessionCookieName}=${fifth.cookieToken}")
            header(HttpHeaders.Origin, origin)
            header(BROWSER_CSRF_HEADER, fifth.csrfToken)
        }
        assertEquals(HttpStatusCode.NoContent, logoutAll.status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/me") { header(HttpHeaders.Cookie, "${env.browserSessionCookieName}=${sixth.cookieToken}") }.status,
        )
    }

    @Test
    fun `browser auth never falls back to dev user and account deletion revokes sessions`() = testApplication {
        val env = browserTestEnv("browser-session-delete")
        application { installModule(env) }
        val userId = registerAndroidUser("browser.three")
        val service = BrowserSessionService(env)

        val stale = service.create(userId)
        service.revoke(stale.cookieToken)
        val staleCookie = "${env.browserSessionCookieName}=${stale.cookieToken}"
        // devMode is false: a stale browser cookie must not fall back to the dev profile.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me") { header(HttpHeaders.Cookie, staleCookie) }.status)

        val created = service.create(userId)
        val cookie = "${env.browserSessionCookieName}=${created.cookieToken}"
        TelegramOidcService(env, FishingService()).start(
            TelegramOidcService.Kind.LINK,
            userId,
            null,
            "$origin/api/browser/auth/telegram/callback",
        )
        val deleted = client.post("/api/account/delete") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, origin)
            header(BROWSER_CSRF_HEADER, created.csrfToken)
        }
        assertEquals(HttpStatusCode.NoContent, deleted.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me") { header(HttpHeaders.Cookie, cookie) }.status)
        val session = client.get("/api/browser/session") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(false, json.decodeFromString<SessionResponse>(session.bodyAsText()).authenticated)
        assertEquals(0L, transaction { BrowserSessions.select { BrowserSessions.userId eq userId }.count() })
        assertEquals(0L, transaction { TelegramOidcStates.select { TelegramOidcStates.requesterUserId eq userId }.count() })
        assertEquals(0, transaction { Users.select { Users.id eq userId }.count() }.toInt())
    }

    @Test
    fun `extra allowed origin is accepted for browser mutations`() = testApplication {
        val env = browserTestEnv("browser-session-origin")
        application { installModule(env) }
        val userId = registerAndroidUser("browser.four")
        val created = BrowserSessionService(env).create(userId)
        val cookie = "${env.browserSessionCookieName}=${created.cookieToken}"

        val response = client.post("/api/nickname") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://staging.tg-games.example")
            header(BROWSER_CSRF_HEADER, created.csrfToken)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"Staging Angler"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
    }

    private fun browserTestEnv(name: String) = testEnv(name).copy(
        botToken = "test-bot-token",
        botName = "river_king_bot",
        publicBaseUrl = origin,
        devMode = false,
        browserAllowedOrigins = listOf("https://staging.tg-games.example"),
    )

    private fun Application.installModule(env: Env) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(DoubleReceive)
        installSessions(env)
        DB.init(env)
        apiRoutes(env)
        publicPagesRoutes(env)
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.registerAndroidUser(login: String): Long {
        val register = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"$login","password":"password123","language":"en"}""")
        }
        assertEquals(HttpStatusCode.OK, register.status)
        return json.decodeFromString<AuthResponse>(register.bodyAsText()).user.id
    }

    private fun HttpRequestBuilder.androidClientHeaders() {
        header("X-RiverKing-App-Platform", "android")
        header("X-RiverKing-App-Channel", "direct")
        header("X-RiverKing-App-Version-Code", AndroidReleaseFixture.versionCode.toString())
        header("X-RiverKing-App-Version-Name", "0.4.1")
    }

    private fun expireSessions(userId: Long, idle: Instant? = null, absolute: Instant? = null) {
        transaction {
            BrowserSessions.update({ BrowserSessions.userId eq userId }) {
                idle?.let { at -> it[idleExpiresAt] = at }
                absolute?.let { at -> it[absoluteExpiresAt] = at }
            }
        }
    }

    @Test
    fun `origin normalization rejects foreign hosts and accepts equivalent forms`() {
        assertEquals("https://riverking.example", normalizeOrigin("https://RiverKing.Example/"))
        assertEquals("https://riverking.example", normalizeOrigin("https://riverking.example:443"))
        assertEquals("http://localhost:8080", normalizeOrigin("http://localhost:8080/app"))
        assertNull(normalizeOrigin("null"))
        assertNull(normalizeOrigin("ftp://riverking.example"))
        assertNull(normalizeOrigin(""))
    }
}
