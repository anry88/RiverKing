package app

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender

import db.DB
import db.PasswordCredentials
import db.Users
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import util.Metrics
import support.AndroidReleaseFixture
import support.testEnv
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BrowserAccountRoutesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val origin = "https://riverking.example"

    @Serializable
    private data class BrowserUser(val id: Long, val username: String? = null, val needsNickname: Boolean)

    @Serializable
    private data class BrowserSession(
        val authenticated: Boolean,
        val user: BrowserUser? = null,
        val csrfToken: String? = null,
    )

    @Serializable
    private data class AndroidAuthUser(val id: Long, val needsNickname: Boolean)

    @Serializable
    private data class AndroidAuthResponse(val accessToken: String, val user: AndroidAuthUser)

    @Test
    fun `browser registration and android login share one profile`() = testApplication {
        val env = accountEnv("browser-shared-profile")
        application { installModule(env) }

        val registered = browserRegister("river.shared", "password123", language = "ru")
        assertEquals(true, registered.authenticated)
        assertEquals(true, registered.user?.needsNickname)
        val userId = assertNotNull(registered.user).id

        val session = client.get("/api/browser/session") {
            header(HttpHeaders.Cookie, registered.cookie)
        }
        assertEquals(HttpStatusCode.OK, session.status)
        val sessionBody = json.decodeFromString<BrowserSession>(session.bodyAsText())
        assertEquals(true, sessionBody.authenticated)
        assertEquals(userId, sessionBody.user?.id)
        assertEquals(registered.session.csrfToken, sessionBody.csrfToken)

        val nickname = client.post("/api/nickname") {
            browserMutation(registered)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"River Shared"}""")
        }
        assertEquals(HttpStatusCode.OK, nickname.status)

        val me = client.get("/api/me") { header(HttpHeaders.Cookie, registered.cookie) }
        assertEquals(HttpStatusCode.OK, me.status)
        assertEquals(userId, json.parseToJsonElement(me.bodyAsText()).jsonObject.getValue("id").jsonPrimitive.content.toLong())
        assertEquals(false, json.parseToJsonElement(me.bodyAsText()).jsonObject.getValue("needsNickname").jsonPrimitive.boolean)

        val androidLogin = client.post("/api/auth/password/login") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"river.shared","password":"password123"}""")
        }
        assertEquals(HttpStatusCode.OK, androidLogin.status)
        val android = json.decodeFromString<AndroidAuthResponse>(androidLogin.bodyAsText())
        assertEquals(userId, android.user.id)
        assertEquals(false, android.user.needsNickname)

        val androidMe = client.get("/api/me") {
            bearerAuth(android.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, androidMe.status)
        val androidMeBody = json.parseToJsonElement(androidMe.bodyAsText()).jsonObject
        assertEquals(userId, androidMeBody.getValue("id").jsonPrimitive.content.toLong())
        assertEquals("River Shared", androidMeBody.getValue("username").jsonPrimitive.content)
    }

    @Test
    fun `browser auth keeps request metadata but not credentials in telemetry`() = testApplication {
        application { installModule(accountEnv("browser-auth-telemetry")) }
        val logger = LoggerFactory.getLogger("Api") as Logger
        val captured = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(captured)
        try {
            val login = "test.telemetry"
            val password = "SyntheticPasswordOnly_20261206"
            val pathMarker = "SyntheticPathMarkerOnly20261206"
            val queryMarker = "SyntheticQueryMarkerOnly20261206"
            assertEquals(HttpStatusCode.OK, browserRegisterRaw(login, password).status)
            assertEquals(HttpStatusCode.OK, browserLoginRaw(login, password).status)
            val statusPath = "/api/browser/auth/telegram/bot/status"
            assertEquals(HttpStatusCode.OK, client.get("$statusPath/$pathMarker?probe=$queryMarker").status)

            val lines = captured.list.joinToString("\n") { it.formattedMessage }
            val metrics = Metrics.dump()
            for (marker in listOf(login, password, pathMarker, queryMarker)) {
                assertFalse(lines.contains(marker), "Request data must not appear in the API log")
                assertFalse(metrics.contains(marker), "Request data must not appear in metrics")
            }
            assertTrue(lines.contains("call POST /api/browser/auth/password/login"))
            assertTrue(lines.contains("done GET $statusPath/{token} status=200"))
            assertTrue(metrics.lineSequence().any {
                it.startsWith("api_call_status_total{") &&
                    it.contains("path=\"$statusPath/{token}\"") && it.contains("status=\"200\"")
            })
        } finally {
            logger.detachAppender(captured)
            captured.stop()
        }
    }

    @Test
    fun `browser login locks an account after repeated wrong passwords`() = testApplication {
        val env = accountEnv("browser-login-limit").copy(authLoginMaxAttempts = 3, authLoginWindowMinutes = 15)
        application { installModule(env) }
        androidRegister("river.locked", "password123")

        repeat(3) { attempt ->
            val response = browserLoginRaw("river.locked", "wrong-password")
            assertEquals(HttpStatusCode.Unauthorized, response.status, "attempt ${attempt + 1} should be a normal rejection")
        }

        val locked = browserLoginRaw("river.locked", "wrong-password")
        assertEquals(HttpStatusCode.TooManyRequests, locked.status)
        assertEquals("too_many_attempts", errorCode(locked))
        assertNotNull(locked.headers[HttpHeaders.RetryAfter])

        val correctWhileLocked = browserLoginRaw("river.locked", "password123")
        assertEquals(HttpStatusCode.TooManyRequests, correctWhileLocked.status)

        // A different login keeps working while the attacked one is locked.
        androidRegister("river.bystander", "password123")
        assertEquals(HttpStatusCode.OK, browserLoginRaw("river.bystander", "password123").status)
    }

    @Test
    fun `successful login resets the failed attempt budget`() = testApplication {
        val env = accountEnv("browser-login-reset").copy(authLoginMaxAttempts = 3, authLoginWindowMinutes = 15)
        application { installModule(env) }
        androidRegister("river.reset", "password123")

        repeat(2) { assertEquals(HttpStatusCode.Unauthorized, browserLoginRaw("river.reset", "nope-nope").status) }
        assertEquals(HttpStatusCode.OK, browserLoginRaw("river.reset", "password123").status)

        repeat(3) { assertEquals(HttpStatusCode.Unauthorized, browserLoginRaw("river.reset", "nope-nope").status) }
        assertEquals(HttpStatusCode.TooManyRequests, browserLoginRaw("river.reset", "password123").status)
    }

    @Test
    fun `capabilities follow profile and accepted credential`() = testApplication {
        val env = accountEnv("browser-capabilities")
        application { installModule(env) }
        val registered = browserRegister("river.capabilities", "password123")
        val userId = assertNotNull(registered.user).id

        val browserNoTelegram = meCapabilities { header(HttpHeaders.Cookie, registered.cookie) }
        assertEquals(true, browserNoTelegram.getValue("clubs").jsonPrimitive.boolean)
        assertEquals(true, browserNoTelegram.getValue("tournaments").jsonPrimitive.boolean)
        assertEquals(true, browserNoTelegram.getValue("referrals").jsonPrimitive.boolean)
        assertEquals(true, browserNoTelegram.getValue("linkTelegram").jsonPrimitive.boolean)
        assertEquals(false, browserNoTelegram.getValue("telegramNotifications").jsonPrimitive.boolean)
        assertEquals(false, browserNoTelegram.getValue("shareCatchToTelegram").jsonPrimitive.boolean)
        assertEquals(listOf("coins"), browserNoTelegram.getValue("shop").jsonArray.map { it.jsonPrimitive.content })

        val androidLogin = client.post("/api/auth/password/login") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"river.capabilities","password":"password123"}""")
        }
        val android = json.decodeFromString<AndroidAuthResponse>(androidLogin.bodyAsText())
        val androidNoTelegram = meCapabilities {
            bearerAuth(android.accessToken)
            androidClientHeaders()
        }
        assertEquals(true, androidNoTelegram.getValue("linkTelegram").jsonPrimitive.boolean)
        assertEquals(
            listOf("coins", "play"),
            androidNoTelegram.getValue("shop").jsonArray.map { it.jsonPrimitive.content },
        )

        transaction {
            Users.update({ Users.id eq userId }) { it[tgId] = 555000111L }
        }

        val browserLinked = meCapabilities { header(HttpHeaders.Cookie, registered.cookie) }
        assertEquals(false, browserLinked.getValue("linkTelegram").jsonPrimitive.boolean)
        assertEquals(true, browserLinked.getValue("telegramNotifications").jsonPrimitive.boolean)
        assertEquals(true, browserLinked.getValue("shareCatchToTelegram").jsonPrimitive.boolean)
        assertEquals(listOf("coins"), browserLinked.getValue("shop").jsonArray.map { it.jsonPrimitive.content })

        val androidLinked = meCapabilities {
            bearerAuth(android.accessToken)
            androidClientHeaders()
        }
        assertEquals(false, androidLinked.getValue("linkTelegram").jsonPrimitive.boolean)
        assertEquals(
            listOf("coins", "play"),
            androidLinked.getValue("shop").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `browser can start telegram link while legacy android stays gated`() = testApplication {
        val env = accountEnv("browser-telegram-link")
        application { installModule(env) }
        val registered = browserRegister("river.link", "password123")

        val browserStart = client.post("/api/auth/telegram/link/start") {
            header(HttpHeaders.Cookie, registered.cookie)
            header(HttpHeaders.Origin, origin)
        }
        assertEquals(HttpStatusCode.OK, browserStart.status)
        val telegramLink = json.parseToJsonElement(browserStart.bodyAsText())
            .jsonObject.getValue("telegramLink").jsonPrimitive.content
        assertTrue(telegramLink.startsWith("https://t.me/river_king_bot?start=link_"))

        // The same flow without a browser session still requires Android version headers.
        val legacy = client.post("/api/auth/telegram/link/start")
        assertEquals(HttpStatusCode.UpgradeRequired, legacy.status)
    }

    @Test
    fun `browser channel header isolates browser session from a mini app session cookie`() = testApplication {
        val env = accountEnv("browser-channel-isolation")
        application { installModule(env) }

        val registered = browserRegister("river.isolated", "password123")
        val browserUserId = assertNotNull(registered.user).id

        // Log a Telegram Mini App session in the same cookie jar.
        val initData = signedTelegramInitData(
            botToken = env.botToken,
            userJson = """{"id":779,"first_name":"Mini"}""",
        )
        val telegramAuth = client.post("/api/auth/telegram") { header("Telegram-Init-Data", initData) }
        assertEquals(HttpStatusCode.OK, telegramAuth.status)
        val telegramCookie = assertNotNull(telegramAuth.headers[HttpHeaders.SetCookie]).substringBefore(';')

        val bothCookies = listOfNotNull(registered.cookie, telegramCookie).joinToString("; ")
        val startup = client.get("/api/browser/session?profile=1") { header(HttpHeaders.Cookie, bothCookies) }
        assertEquals(HttpStatusCode.OK, startup.status)
        assertEquals("no-store", startup.headers[HttpHeaders.CacheControl])
        val startupBody = json.parseToJsonElement(startup.bodyAsText()).jsonObject
        assertEquals(registered.session.csrfToken, startupBody.getValue("csrfToken").jsonPrimitive.content)
        val profile = startupBody.getValue("profile").jsonObject
        assertEquals(browserUserId, profile.getValue("id").jsonPrimitive.content.toLong())
        assertEquals("""["coins"]""", profile.getValue("capabilities").jsonObject.getValue("shop").toString())
        val foreignBootstrap = client.get("/api/browser/session?profile=1") {
            header(HttpHeaders.Cookie, bothCookies)
            header(HttpHeaders.Origin, "https://other.example")
        }
        assertEquals(HttpStatusCode.Forbidden, foreignBootstrap.status)

        // Without the browser header a Mini App session keeps working.
        val miniApp = client.get("/api/me") { header(HttpHeaders.Cookie, bothCookies) }
        assertEquals(HttpStatusCode.OK, miniApp.status)
        assertEquals("sid", telegramCookie.substringBefore('='))
        val miniAppId = json.parseToJsonElement(miniApp.bodyAsText()).jsonObject
            .getValue("id").jsonPrimitive.content.toLong()
        assertTrue(miniAppId != browserUserId)

        // With the header the browser session wins and is never confused with sid.
        val browser = client.get("/api/me") {
            header(HttpHeaders.Cookie, bothCookies)
            header(BROWSER_CLIENT_HEADER, BROWSER_CLIENT_VALUE)
        }
        assertEquals(HttpStatusCode.OK, browser.status)
        val browserId = json.parseToJsonElement(browser.bodyAsText()).jsonObject
            .getValue("id").jsonPrimitive.content.toLong()
        assertEquals(browserUserId, browserId)
        assertEquals(
            listOf("coins"),
            json.parseToJsonElement(browser.bodyAsText()).jsonObject
                .getValue("capabilities").jsonObject.getValue("shop").jsonArray.map { it.jsonPrimitive.content },
        )

        // Browser header without a valid browser session is rejected, never downgraded to sid.
        val downgraded = client.get("/api/me") {
            header(HttpHeaders.Cookie, telegramCookie)
            header(BROWSER_CLIENT_HEADER, BROWSER_CLIENT_VALUE)
        }
        assertEquals(HttpStatusCode.Unauthorized, downgraded.status)
    }

    @Test
    fun `duplicate sign-up and account deletion never touch another profile`() = testApplication {
        val env = accountEnv("browser-duplicates")
        application { installModule(env) }
        val first = browserRegister("river.first", "password123")
        val second = browserRegister("river.second", "password123")
        val firstId = assertNotNull(first.user).id
        val secondId = assertNotNull(second.user).id
        assertTrue(firstId != secondId)

        val duplicate = browserRegisterRaw("river.first", "another-password")
        assertEquals(HttpStatusCode.BadRequest, duplicate.status)
        assertEquals("login_taken", errorCode(duplicate))
        assertEquals(1, passwordCredentialCount("river.first"))

        val delete = client.post("/api/account/delete") { browserMutation(first) }
        assertEquals(HttpStatusCode.NoContent, delete.status)

        val deletedSession = client.get("/api/me") { header(HttpHeaders.Cookie, first.cookie) }
        assertEquals(HttpStatusCode.Unauthorized, deletedSession.status)
        assertEquals(HttpStatusCode.Unauthorized, browserLoginRaw("river.first", "password123").status)

        val survivorMe = client.get("/api/me") { header(HttpHeaders.Cookie, second.cookie) }
        assertEquals(HttpStatusCode.OK, survivorMe.status)
        assertEquals(secondId, json.parseToJsonElement(survivorMe.bodyAsText()).jsonObject.getValue("id").jsonPrimitive.content.toLong())
        assertEquals(HttpStatusCode.OK, browserLoginRaw("river.second", "password123").status)
    }

    private data class BrowserRegistration(val session: BrowserSession, val cookie: String) {
        val authenticated get() = session.authenticated
        val user get() = session.user
    }

    private fun Application.installModule(env: Env) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(DoubleReceive)
        installSessions(env)
        DB.init(env)
        apiRoutes(env)
        publicPagesRoutes(env)
    }

    private suspend fun ApplicationTestBuilder.browserRegister(
        login: String,
        password: String,
        language: String = "en",
    ): BrowserRegistration {
        val response = browserRegisterRaw(login, password, language)
        assertEquals(HttpStatusCode.OK, response.status)
        val cookieHeader = assertNotNull(response.headers[HttpHeaders.SetCookie]).substringBefore(';')
        val session = json.decodeFromString<BrowserSession>(response.bodyAsText())
        return BrowserRegistration(session, cookieHeader)
    }

    private suspend fun ApplicationTestBuilder.browserRegisterRaw(
        login: String,
        password: String,
        language: String = "en",
    ): HttpResponse = client.post("/api/browser/auth/password/register") {
        header(HttpHeaders.Origin, origin)
        header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        setBody("""{"login":"$login","password":"$password","language":"$language"}""")
    }

    private suspend fun ApplicationTestBuilder.browserLoginRaw(login: String, password: String): HttpResponse =
        client.post("/api/browser/auth/password/login") {
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"$login","password":"$password"}""")
        }

    private suspend fun ApplicationTestBuilder.androidRegister(login: String, password: String) {
        val response = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"$login","password":"$password","language":"en"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
    }

    private fun HttpRequestBuilder.browserMutation(registration: BrowserRegistration) {
        header(HttpHeaders.Cookie, registration.cookie)
        header(HttpHeaders.Origin, origin)
        header(BROWSER_CSRF_HEADER, registration.session.csrfToken)
    }

    private suspend fun ApplicationTestBuilder.meCapabilities(
        request: HttpRequestBuilder.() -> Unit,
    ) = json.parseToJsonElement(client.get("/api/me", request).bodyAsText())
        .jsonObject
        .getValue("capabilities")
        .jsonObject

    private fun HttpRequestBuilder.androidClientHeaders() {
        header("X-RiverKing-App-Platform", "android")
        header("X-RiverKing-App-Channel", "direct")
        header("X-RiverKing-App-Version-Code", AndroidReleaseFixture.versionCode.toString())
        header("X-RiverKing-App-Version-Name", "0.4.14")
    }

    private fun accountEnv(name: String) = testEnv(name).copy(
        botToken = "test-bot-token",
        botName = "river_king_bot",
        publicBaseUrl = origin,
        devMode = false,
    )

    private suspend fun errorCode(response: HttpResponse): String? = runCatching {
        json.parseToJsonElement(response.bodyAsText()).jsonObject["error"]?.jsonPrimitive?.content
    }.getOrNull()

    private fun passwordCredentialCount(login: String): Int = transaction {
        PasswordCredentials.select { PasswordCredentials.login eq login }.count().toInt()
    }

    private fun signedTelegramInitData(botToken: String, userJson: String): String {
        val params = linkedMapOf(
            "auth_date" to "1710000000",
            "query_id" to "AAEAAAE",
            "user" to userJson,
        )
        val dataCheckString = params.toList()
            .sortedBy { it.first }
            .joinToString("\n") { (key, value) -> "$key=$value" }
        val secretKey = hmacSha256("WebAppData".toByteArray(StandardCharsets.UTF_8), botToken.toByteArray(StandardCharsets.UTF_8))
        val hash = hmacSha256(secretKey, dataCheckString.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val encodedParams = params.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, StandardCharsets.UTF_8)}=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        }
        return "$encodedParams&hash=$hash"
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
