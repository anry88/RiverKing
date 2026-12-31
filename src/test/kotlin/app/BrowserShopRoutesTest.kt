package app

import db.AuthIdentities
import db.DB
import db.InventoryLures
import db.Lures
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import service.FishingService
import support.AndroidReleaseFixture
import support.testEnv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BrowserShopRoutesTest {
    @get:org.junit.Rule val database = support.BaitTestDatabase()

    @Test
    fun catalogBaitsKeepBrowserCoinOnlyAndGrantDisplayedContents() = testApplication {
        val env = database.configure(shopTestEnv("shop-baits")).copy(baitFishingEnabled = true)
        application { installModule(env) }
        val (_, uid) = registerUser("shop.baits")
        val session = BrowserSessionService(env).create(uid)
        val cookie = session.cookieHeader(env)
        val response = client.get("/api/shop") { header(HttpHeaders.Cookie, cookie) }
        val packs = json.decodeFromString<List<ShopCategory>>(response.bodyAsText()).flatMap { it.packs }
        assertTrue(packs.isNotEmpty() && packs.all { it.coinOnly && it.coinPrice != null })
        assertTrue(packs.none { "boost" in it.id })
        setCoins(uid, 360)
        val bought = client.post("/api/shop/fresh_topup_s/coins") { browserHeaders(cookie, session) }
        assertEquals(HttpStatusCode.OK, bought.status)
        assertEquals(0, coins(uid))
        assertEquals(20, inventoryQty(uid, "Кукуруза"))
        assertEquals(15, inventoryQty(uid, "Дождевой червь"))
        assertPaymentUnavailable(client.post("/api/shop/fresh_boost_s") { browserHeaders(cookie, session) })
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val origin = "https://riverking.example"

    @Serializable
    private data class AuthResponse(val accessToken: String, val user: AuthUser)

    @Serializable
    private data class AuthUser(val id: Long)

    @Serializable
    private data class ShopPack(
        val id: String,
        val coinPrice: Int? = null,
        val coinOnly: Boolean = false,
    )

    @Serializable
    private data class ShopCategory(val id: String, val packs: List<ShopPack>)

    @Serializable
    private data class BuyResponse(val lures: List<Lure>, val currentLureId: Long? = null)

    @Serializable
    private data class Lure(val name: String, val qty: Int)

    @Test
    fun `browser catalog contains only coin-priced packages while other channels keep all`() = testApplication {
        val env = shopTestEnv("shop-catalog")
        application { installModule(env) }
        val registered = registerUser("shop.catalog")
        val cookieSession = BrowserSessionService(env).create(registered.second)

        val browser = client.get("/api/shop") { header(HttpHeaders.Cookie, cookieSession.cookieHeader(env)) }
        assertEquals(HttpStatusCode.OK, browser.status)
        val browserCatalog = json.decodeFromString<List<ShopCategory>>(browser.bodyAsText())
        assertTrue(browserCatalog.isNotEmpty())
        val browserPacks = browserCatalog.flatMap { it.packs }
        assertTrue(browserPacks.isNotEmpty())
        assertTrue(browserPacks.all { it.coinPrice != null }, "browser catalog exposed a package without a coin price")
        assertTrue(browserPacks.all { it.coinOnly })
        assertTrue(browserPacks.none { it.id.startsWith("autofish") }, "autofish has no coin price and must not be sold in a browser")

        val android = client.get("/api/shop") {
            bearerAuth(registered.first)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, android.status)
        val androidPacks = json.decodeFromString<List<ShopCategory>>(android.bodyAsText()).flatMap { it.packs }
        assertTrue(androidPacks.any { it.coinPrice == null }, "non-browser catalog should keep Telegram Stars packages")
        assertTrue(androidPacks.any { it.id.startsWith("autofish") })
        assertTrue(androidPacks.all { !it.coinOnly })

        // Android direct keeps coin purchases under its bearer credential.
        FishingService().addCoins(registered.second, 400)
        val androidCoins = client.post("/api/shop/fresh_topup_s/coins") {
            bearerAuth(registered.first)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, androidCoins.status)
        assertEquals(40, coins(registered.second))
    }

    @Test
    fun `browser session cannot buy with stars or complete play billing even with linked telegram`() = testApplication {
        val env = shopTestEnv("shop-blocks")
        application { installModule(env) }
        val registered = registerUser("shop.blocks")
        val userId = registered.second
        linkTelegram(userId, 987654321L)
        FishingService().addCoins(userId, 1_000)
        val session = BrowserSessionService(env).create(userId)
        val cookie = session.cookieHeader(env)
        val freshPeacefulBefore = inventoryQty(userId, "Пресная мирная")
        val freshPredatorBefore = inventoryQty(userId, "Пресная хищная")

        val stars = client.post("/api/shop/fresh_topup_s") {
            browserHeaders(cookie, session)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"telegramChargeId":"tg-1","amount":20,"currency":"XTR"}""")
        }
        assertPaymentUnavailable(stars)
        assertEquals(1_000, coins(userId))

        val play = client.post("/api/shop/fresh_topup_s/play/complete") {
            browserHeaders(cookie, session)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token"}""")
        }
        assertPaymentUnavailable(play)
        assertEquals(1_000, coins(userId))

        val invoice = client.post("/api/create-invoice") {
            browserHeaders(cookie, session)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"initData":"x","productId":"fresh_topup_s"}""")
        }
        assertPaymentUnavailable(invoice)
        assertEquals(freshPeacefulBefore, inventoryQty(userId, "Пресная мирная"))
        assertEquals(freshPredatorBefore, inventoryQty(userId, "Пресная хищная"))

        val coins = client.post("/api/shop/fresh_topup_s/coins") { browserHeaders(cookie, session) }
        assertEquals(HttpStatusCode.OK, coins.status)
        val bought = json.decodeFromString<BuyResponse>(coins.bodyAsText())
        assertEquals(640, coins(userId))
        assertEquals(10, bought.lures.filter { it.name == "Пресная мирная" }.sumOf { it.qty } - freshPeacefulBefore)
        assertEquals(10, bought.lures.filter { it.name == "Пресная хищная" }.sumOf { it.qty } - freshPredatorBefore)

        setCoins(userId, 100)
        val tooExpensive = client.post("/api/shop/fresh_stock_m/coins") { browserHeaders(cookie, session) }
        assertEquals(HttpStatusCode.BadRequest, tooExpensive.status)
        assertEquals("not_enough_coins", json.parseToJsonElement(tooExpensive.bodyAsText()).jsonObject["error"]?.jsonPrimitive?.content)
        assertEquals(100, coins(userId))
        assertEquals(freshPeacefulBefore + 10, inventoryQty(userId, "Пресная мирная"))
        assertEquals(freshPredatorBefore + 10, inventoryQty(userId, "Пресная хищная"))
    }

    @Test
    fun `parallel browser coin purchases never overspend a profile`() = testApplication {
        val env = shopTestEnv("shop-parallel")
        application { installModule(env) }
        val registered = registerUser("shop.parallel")
        val userId = registered.second
        FishingService().addCoins(userId, 400)
        val session = BrowserSessionService(env).create(userId)
        val cookie = session.cookieHeader(env)
        val freshPeacefulBefore = inventoryQty(userId, "Пресная мирная")
        val freshPredatorBefore = inventoryQty(userId, "Пресная хищная")

        val responses = coroutineScope {
            (1..2).map {
                async {
                    client.post("/api/shop/fresh_topup_s/coins") { browserHeaders(cookie, session) }
                }
            }.awaitAll()
        }

        assertEquals(1, responses.count { it.status == HttpStatusCode.OK }, "only one purchase fits the balance")
        assertEquals(1, responses.count { it.status == HttpStatusCode.BadRequest })
        assertEquals(40, coins(userId))
        assertEquals(freshPeacefulBefore + 10, inventoryQty(userId, "Пресная мирная"))
        assertEquals(freshPredatorBefore + 10, inventoryQty(userId, "Пресная хищная"))
    }

    private fun BrowserSessionService.Created.cookieHeader(env: Env) =
        "${env.browserSessionCookieName}=$cookieToken"

    private suspend fun assertPaymentUnavailable(response: HttpResponse) {
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(
            "payment_method_unavailable",
            json.parseToJsonElement(response.bodyAsText()).jsonObject["error"]?.jsonPrimitive?.content,
        )
    }

    private fun shopTestEnv(name: String) = testEnv(name).copy(
        botToken = "test-bot-token",
        botName = "river_king_bot",
        publicBaseUrl = origin,
        devMode = false,
    )

    private fun Application.installModule(env: Env) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(DoubleReceive)
        installSessions(env)
        DB.init(env)
        apiRoutes(env)
        publicPagesRoutes(env)
    }

    private suspend fun ApplicationTestBuilder.registerUser(login: String): Pair<String, Long> {
        val response = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"$login","password":"password123","language":"en"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = json.decodeFromString<AuthResponse>(response.bodyAsText())
        return body.accessToken to body.user.id
    }

    private fun HttpRequestBuilder.androidClientHeaders() {
        header("X-RiverKing-App-Platform", "android")
        header("X-RiverKing-App-Channel", "direct")
        header("X-RiverKing-App-Version-Code", AndroidReleaseFixture.versionCode.toString())
        header("X-RiverKing-App-Version-Name", "0.4.1")
    }

    private fun HttpRequestBuilder.browserHeaders(cookie: String, session: BrowserSessionService.Created) {
        header(HttpHeaders.Cookie, cookie)
        header(HttpHeaders.Origin, origin)
        header(BROWSER_CSRF_HEADER, session.csrfToken)
    }

    private fun linkTelegram(userId: Long, telegramId: Long) = transaction {
        AuthIdentities.insert {
            it[AuthIdentities.userId] = userId
            it[provider] = "telegram"
            it[subject] = telegramId.toString()
        }
    }

    private fun coins(userId: Long): Long = transaction {
        Users.select { Users.id eq userId }.single()[Users.coins]
    }

    private fun setCoins(userId: Long, value: Long) = transaction {
        Users.update({ Users.id eq userId }) { it[coins] = value }
    }

    private fun inventoryQty(userId: Long, lureName: String): Int = transaction {
        (InventoryLures innerJoin Lures)
            .select { (InventoryLures.userId eq userId) and (Lures.name eq lureName) }
            .sumOf { it[InventoryLures.qty] }
    }
}
