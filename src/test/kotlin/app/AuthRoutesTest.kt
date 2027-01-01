package app

import db.AchievementProgress
import db.Achievements
import db.BaitCraftLog
import db.Catches
import db.Clubs
import db.ClubWeeklyRewards
import db.DB
import db.Fish
import db.KeepnetInventory
import db.Locations
import db.UserPrizes
import db.Users
import io.ktor.client.call.body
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
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondText
import io.ktor.server.routing.routing
import io.ktor.server.routing.post
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import service.AndroidUpdateService
import service.ClubService
import service.ClubQuestService
import service.CastZoneDTO
import service.CastZonePointDTO
import service.FishingService
import service.PlayPurchaseVerificationResult
import service.PlayPurchaseVerifier
import service.SpecialEventFishSpec
import service.SpecialEventPrizeConfig
import service.SpecialEventService
import service.TournamentService
import service.VerifiedPlayLineItem
import service.VerifiedPlayPurchase
import support.AndroidReleaseFixture
import support.BaitTestDatabase
import support.testEnv
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuthRoutesTest {
    @get:org.junit.Rule val baitDatabase = BaitTestDatabase()
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class AuthResponse(
        val accessToken: String,
        val refreshToken: String,
        val user: AuthUser,
    )

    @Serializable
    private data class AuthUser(
        val id: Long,
        val needsNickname: Boolean,
        val language: String,
    )

    @Serializable
    private data class ReferralResponse(
        val token: String,
        val invited: List<String>,
        val link: String,
        val telegramLink: String,
        val androidShareText: String,
        val webFallbackLink: String,
    )

    @Serializable
    private data class UpdateResponse(
        val status: String,
        val latestVersionCode: Int,
        val latestVersionName: String,
        val minSupportedVersionCode: Int,
        val mandatory: Boolean,
        val releaseNotes: List<String>,
        val installMode: String,
        val installUrl: String,
        val fallbackUrl: String? = null,
        val downloadFileName: String? = null,
    )

    @Test
    fun `player claims pending prizes by source and each grant is applied once`() = testApplication {
        application { installAuthTestModule(testEnv("pending-prizes")) }
        val player = registerPasswordUser(client, "prizes.qa", "password123")
        val uid = player.user.id
        val now = Instant.now()
        val tournament = TournamentService().createTournament(
            nameRu = "Кубок", nameEn = "Cup", start = now.minusSeconds(7200), end = now.minusSeconds(3600),
            fish = null, location = null, metric = "largest", prizePlaces = 1, prizes = "[]",
        )
        val (tournamentPrize, clubPrize, originalCoins) = transaction {
            val club = Clubs.insertAndGetId {
                it[name] = "Prize Club"
                it[presidentId] = uid
            }
            val tournamentPrize = UserPrizes.insertAndGetId {
                it[userId] = uid
                it[tournamentId] = tournament
                it[packageId] = "bundle_whale"
                it[rank] = 1
            }
            val clubPrize = ClubWeeklyRewards.insertAndGetId {
                it[userId] = uid
                it[clubId] = club
                it[weekStart] = LocalDate.now(ZoneId.of("UTC"))
                it[coins] = 50
            }
            Triple(tournamentPrize.value, clubPrize.value, Users.select { Users.id eq uid }.single()[Users.coins])
        }
        assertEquals(tournamentPrize, clubPrize, "fixture uses overlapping source IDs")
        suspend fun pending() = json.parseToJsonElement(client.get("/api/prizes") {
            bearerAuth(player.accessToken)
            androidClientHeaders()
        }.bodyAsText()).jsonArray
        suspend fun claim(source: String) = client.post("/api/prizes/$tournamentPrize/claim?source=$source") {
            bearerAuth(player.accessToken)
            androidClientHeaders()
        }.status

        val prizes = pending().associateBy { it.jsonObject["source"]?.jsonPrimitive?.content ?: "tournament" }
        assertEquals(setOf("club", "tournament"), prizes.keys)
        assertEquals("Whale Crate", prizes.getValue("tournament").jsonObject.getValue("displayName").jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, claim("tournament"))
        assertEquals(HttpStatusCode.BadRequest, claim("tournament"))
        assertEquals("club", pending().single().jsonObject.getValue("source").jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, claim("club"))
        assertEquals(HttpStatusCode.BadRequest, claim("club"))
        assertEquals(0, pending().size)
        assertEquals(originalCoins + 50, transaction { Users.select { Users.id eq uid }.single()[Users.coins] })
    }

    @Test
    fun `achievement pack names match the localized store before first shop visit`() = testApplication {
        val env = baitDatabase.configure(testEnv("achievement-packs")).copy(devMode = false, baitFishingEnabled = true)
        application { installAuthTestModule(env) }
        for (language in listOf("ru", "en")) {
            val player = registerPasswordUser(client, "reward.$language", "password123", language)
            transaction {
                val koi = Achievements.selectAll().where { Achievements.code eq "koi_collector" }.single()[Achievements.id]
                AchievementProgress.insert {
                    it[userId] = player.user.id
                    it[achievementId] = koi
                    it[level] = 2
                }
            }
            val claim = client.post("/api/achievements/koi_collector/claim") {
                androidClientHeaders()
                bearerAuth(player.accessToken)
            }
            assertEquals(HttpStatusCode.OK, claim.status)
            val prizes = json.parseToJsonElement(claim.bodyAsText()).jsonObject.getValue("rewards").jsonArray.map { it.jsonObject }
            val shop = client.get("/api/shop") {
                androidClientHeaders()
                bearerAuth(player.accessToken)
            }
            val packs = json.parseToJsonElement(shop.bodyAsText()).jsonArray.flatMap { it.jsonObject.getValue("packs").jsonArray }
                .associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("name").jsonPrimitive.content }
            assertEquals(listOf("fresh_topup_s", "fresh_stock_m"), prizes.map { it.getValue("pack").jsonPrimitive.content })
            for (prize in prizes) {
                val id = prize.getValue("pack").jsonPrimitive.content
                assertEquals(packs.getValue(id), prize.getValue("displayName").jsonPrimitive.content)
                assertTrue(packs.getValue(id) != id)
            }
        }
    }

    @Test
    fun `telegram achievements page in place and claim only once for their owner`() = testApplication {
        val env = testEnv("awards-chat").copy(botToken = "fake", telegramWebhookSecret = "fixture")
        val bot = TelegramBot("fake", client)
        application {
            installAuthTestModule(env)
            botRoutes(env, bot)
        }
        var text = ""
        var keys = emptyList<InlineKeyboardButton>()
        val methods = mutableListOf<String>()
        externalServices {
            hosts("https://api.telegram.org") {
                routing {
                    post("/botfake/{method}") {
                        val method = call.parameters["method"]!!
                        if (method != "answerCallbackQuery") {
                            methods += method
                            val params = call.receiveParameters()
                            if (method == "editMessageText") assertEquals("42", params["message_id"])
                            text = requireNotNull(params["text"])
                            keys = json.decodeFromString<InlineKeyboardMarkup>(requireNotNull(params["reply_markup"]))
                                .inline_keyboard.flatten()
                        }
                        call.respondText("""{"ok":true}""")
                    }
                }
            }
        }
        suspend fun send(button: String? = null, sender: Long = 777, language: String = "ru") {
            val from = """{"id":$sender,"language_code":"$language"}"""
            val message = """{"message_id":42,"chat":{"id":777},"from":$from,"text":"/achievements"}"""
            val response = client.post("/bot") {
                header("X-Telegram-Bot-Api-Secret-Token", env.telegramWebhookSecret)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(if (button == null) """{"message":$message}""" else
                    """{"callback_query":{"id":"cb","from":$from,"data":"$button","message":$message}}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        }
        startApplication()
        val fishing = FishingService()
        val uid = fishing.ensureUserByTgId(777, language = "ru")
        transaction {
            val koi = Achievements.selectAll().where { Achievements.code eq "koi_collector" }.single()[Achievements.id]
            AchievementProgress.insert {
                it[userId] = uid
                it[achievementId] = koi
                it[level] = 1
            }
        }
        fun stock() = fishing.listLures(uid).sumOf { it.qty }
        fun key(label: String) = keys.single { it.text == label }.callback_data
        send()
        assertTrue(text.startsWith("Достижения\n\n🎁 Коллекционер Кои"))
        assertEquals(10, text.lines().count { it.startsWith("Прогресс ") })
        val claim = keys.single { "Забрать" in it.text }.callback_data
        send(key("›"), 778)
        send(claim, 778)
        assertEquals(listOf("sendMessage"), methods)
        send(key("›"))
        assertTrue("11–20 /" in text && keys.none { "Забрать" in it.text })
        send(key("‹"))
        val before = stock()
        send(claim)
        assertTrue("Награда за достижение получена" in text && keys.none { "Забрать" in it.text })
        val after = stock()
        assertTrue(after > before)
        send(claim)
        assertEquals(after, stock())
        assertTrue("уже получена" in text)
        assertEquals(List(4) { "editMessageText" }, methods.drop(1))
        send(sender = 779, language = "en")
        assertTrue(text.startsWith("Achievements") && "1–10 /" in text)
        repeat(2) { send(key("›"), 779, "en") }
        assertEquals(listOf("‹"), keys.map { it.text })
    }

    @Test
    fun `telegram fish catalog includes event species once and keeps the filter on back`() = testApplication {
        val env = baitDatabase.configure(testEnv("event-fish-chat")).copy(baitFishingEnabled = true)
        application { installAuthTestModule(env) }
        var text = ""
        var keys = emptyList<InlineKeyboardButton>()
        externalServices {
            hosts("https://api.telegram.org") {
                routing {
                    post("/botfake/{method}") {
                        val params = call.receiveParameters()
                        text = requireNotNull(params["text"])
                        keys = json.decodeFromString<InlineKeyboardMarkup>(requireNotNull(params["reply_markup"]))
                            .inline_keyboard.flatten()
                        call.respondText("""{"ok":true}""")
                    }
                }
            }
        }
        val uid = registerPasswordUser(client, "events.bot", "password123", "en").user.id
        val fishing = FishingService()
        val fish = fishing.guide("en").fish
        val exclusive = fish.first { it.locationIds.isEmpty() }
        val shared = fish.first { it.locationIds.isNotEmpty() }
        val events = SpecialEventService()
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val now = Instant.now()
        fun event(name: String, start: Long) = events.createEvent(name, name, now.plusSeconds(start),
            now.plusSeconds(start + 3600), null, null, listOf(exclusive, shared).map { SpecialEventFishSpec(it.id, 1.0) },
            prizes, prizes, prizes)
        event("Old Bay", -5400)
        event("Blue Bay", -1800)
        event("Next Bay", 1800)
        val book = FishingBookBot(TelegramBot("fake", client), fishing)
        suspend fun press(label: String) {
            val key = keys.single { it.text == label }.callback_data.substringAfter(':')
            book.show(uid, 15, "en", edit = 10, callback = key)
        }
        book.show(uid, 15, "en", "fish", exclusive.name)
        assertEquals(1, keys.count { it.text == exclusive.name })
        book.show(uid, 15, "en", "fish")
        press("Event fish")
        val filtered = text
        assertEquals(1, keys.count { it.text == shared.name })
        press(exclusive.name)
        assertTrue("Old Bay" in text && "Blue Bay" in text && "Next Bay" !in text)
        press("‹ Back")
        assertEquals(filtered, text)
        press(shared.name)
        assertTrue(shared.locations.first() in text && "Old Bay" in text)
        book.show(uid, 15, "en", "fish", "Blue Bay")
        assertTrue(keys.any { it.text == exclusive.name })
        book.show(uid, 15, "en", "waters")
        assertTrue(keys.any { it.text == "⭐ Blue Bay" } && keys.any { it.text == "Pond" })
        assertTrue(keys.none { it.text == "Old Bay" || it.text == "Next Bay" })
        press("Past events")
        assertTrue(keys.none { "Blue Bay" in it.text || it.text == "Pond" || it.text == "Next Bay" })
        press("Old Bay")
        press("‹ Back")
        assertTrue(keys.any { it.text == "✓ Past events" } && keys.any { it.text == "Old Bay" })
    }

    @Test
    fun `crafting telegram buttons are scoped and retry the same batch`() = testApplication {
        val env = baitDatabase.configure(testEnv("crafting-chat")).copy(baitFishingEnabled = true)
        application { installAuthTestModule(env) }
        val responses = mutableListOf<Pair<String, InlineKeyboardMarkup>>()
        externalServices {
            hosts("https://api.telegram.org") {
                routing {
                    post("/botfake/{method}") {
                        val params = call.receiveParameters()
                        val text = requireNotNull(params["text"])
                        assertTrue(text.length < 4096)
                        val keys = json.decodeFromString<InlineKeyboardMarkup>(requireNotNull(params["reply_markup"]))
                        assertTrue(keys.inline_keyboard.flatten().all { it.callback_data.toByteArray().size <= 64 })
                        responses.add(text to keys)
                        call.respondText("""{"ok":true}""")
                    }
                }
            }
        }
        val uid = registerPasswordUser(client, "craft.bot", "password123", "en").user.id
        transaction {
            Users.update({ Users.id eq uid }) { it[coins] = 24L }
            KeepnetInventory.insert {
                it[user] = uid
                it[category] = "fresh_predator_large"
                it[units] = 20L
            }
        }
        val book = FishingBookBot(TelegramBot("fake", client), FishingService())
        fun token(label: String) = responses.last().second.inline_keyboard.flatten().first { label in it.text }
            .callback_data.substringAfter(':')
        suspend fun press(key: String, owner: Long = uid) = book.show(owner, 15, "en", edit = 10, callback = key)
        book.show(uid, 15, "en", "work", "Maggot")
        assertTrue("fish from your keepnet and coins" in responses.last().first)
        assertTrue("Leftovers" !in responses.last().first)
        val open = token("Maggot")
        press(open, uid + 1)
        assertEquals(1, responses.size)
        press(open)
        press(token("MAX"))
        val craft = token("Craft ×")
        press(craft)
        assertTrue(responses.last().first.startsWith("Crafted +"))
        press(craft)
        assertTrue(responses.last().first.startsWith("Crafted +"))
        assertEquals(0L, transaction { Users.selectAll().where { Users.id eq uid }.single()[Users.coins] })
        assertEquals(1L, transaction { BaitCraftLog.selectAll().count() })
        val fishing = FishingService()
        val stock = fishing.listLures(uid).filter { it.qty > 0 }
        book.show(uid, 15, "en", "pick")
        fun buttons() = responses.last().second.inline_keyboard
        fun text() = responses.last().first
        fun checkBack() = assertEquals("‹ Back", buttons().single().single().text)
        val choices = buttons().flatten()
        assertEquals(stock.size, choices.size)
        assertTrue(buttons().all { it.size in 1..2 })
        assertTrue(choices.all { "×" in it.text && it.text.take(2) in listOf("🟢", "🟡", "🔴") && it.text in text() })
        assertTrue(text().startsWith("Current bait: ") && "Choose a bait:" in text())
        press(token("Maggot"))
        assertTrue("Current bait: Maggot" in text())
        assertTrue(buttons().flatten().single { "Maggot" in it.text }.text.endsWith("✓"))
        book.show(uid, 15, "en", "waters")
        val waters = buttons().dropLast(1)
        assertTrue(waters.first().size == 2 && waters.flatten().size > 5)
        assertTrue("Choose a fishing spot" in text())
        press(token("Lotus Lake"))
        assertEquals(listOf("✓ Baits", "Fish"), buttons().first().map { it.text })
        assertEquals(28, text().lines().count { it.take(2) in listOf("🟢", "🟡", "🔴") })
        val waterBaits = text()
        press(token("Fish"))
        assertEquals(listOf("Baits", "✓ Fish"), buttons().first().map { it.text })
        assertTrue("1–10 / 47" in text())
        press(token("›"))
        val secondPage = text()
        assertTrue("11–20 / 47" in secondPage)
        val waterFish = buttons()[1].first().text
        press(token(waterFish))
        assertTrue(text().startsWith(waterFish) && "Lotus Lake" in text())
        press(token("‹ Back"))
        assertEquals(secondPage, text())
        press(token("Baits"))
        assertEquals(waterBaits, text())
        press(token("‹ Back"))
        assertEquals(waters.flatten().map { it.text }, buttons().dropLast(1).flatten().map { it.text })
        book.show(uid, 15, "en", "baits")
        val catalog = mutableListOf<String>()
        for (count in listOf(10, 10, 8)) {
            val page = buttons().dropLast(2)
            assertTrue(page.all { it.size == 2 })
            val labels = page.flatten().map { it.text }
            assertEquals(count, labels.size)
            assertTrue(labels.all { it in text() && "Basic" !in it && "Crafted" !in it })
            assertTrue("Crafted" in text() && "Filter" !in buttons().flatten().joinToString { it.text })
            catalog.addAll(labels)
            if (count == 10) press(token("›"))
        }
        assertEquals(28, catalog.distinct().size)
        val thirdPage = text()
        press(token(catalog.last()))
        checkBack()
        assertTrue("Catch rarity" in text() && "Possible catch" !in text() && "🟢" in text())
        press(token("‹ Back"))
        assertEquals(thirdPage, text())
        press(token("Rods"))
        assertEquals(4, text().lines().count { it == "Bonus — Halves the base chance of escape" })
        press(token("Fish"))
        press(token("Rarity"))
        assertEquals(listOf("All", "Common", "Uncommon", "Rare", "Epic", "Mythic", "Legendary", "‹ Back"),
            buttons().flatten().map { it.text })
        press(token("Common"))
        assertTrue(buttons().drop(1).take(5).all { it.size == 2 })
        press(token("›"))
        val filteredPage = text()
        val firstFish = buttons()[1].first().text
        assertTrue(firstFish.first().isLetter() && "$firstFish · Common" in text())
        press(token(firstFish))
        checkBack()
        press(token("‹ Back"))
        assertEquals(filteredPage, text())
        assertTrue("Common" in buttons().first().single().text)
        val fish = fishing.guide("en", includeEvents = true).fish.first { species ->
            species.locations.isNotEmpty() && species.preferences.any { !it.allowed } && species.preferences.any { it.role == "alternatives" }
        }
        book.show(uid, 15, "en", "f.${fish.id}")
        val (description, menu) = responses.last()
        assertEquals(1, description.lines().count { it == "Best baits" })
        assertTrue(listOf("Crafted", "Basic", "Preferred", "Alternatives", "rarity range").none { it in description })
        assertEquals(fish.preferences.filter { it.allowed && it.role == "preferred" }.map { it.name },
            description.substringAfter("Best baits\n").substringBefore("\n\nWaters").trim().lines())
        assertEquals(fish.locations, description.substringAfter("\n\nWaters\n").trim().lines())
        assertEquals("‹ Back", menu.inline_keyboard.single().single().text)
        book.show(uid, 15, "en", "keep")
        assertTrue(responses.last().second.inline_keyboard.isEmpty())
        assertEquals(2, Regex("Freshwater").findAll(responses.last().first).count())
        assertTrue("Per catch" !in responses.last().first)
    }

    @Test
    fun `crafting routes use player language and private balances`() = testApplication {
        val env = baitDatabase.configure(testEnv("crafting-http")).copy(devMode = false, baitFishingEnabled = true)
        application { installAuthTestModule(env) }
        val path = "/api/crafting"
        assertEquals(HttpStatusCode.Unauthorized, client.get("$path/recipes") { androidClientHeaders() }.status)
        val player = registerPasswordUser(client, "craft.qa", "password123", "ru")
        val other = registerPasswordUser(client, "craft.en", "password123", "en")
        val uid = player.user.id
        transaction {
            Users.update({ Users.id eq uid }) { it[coins] = 12L }
            KeepnetInventory.insert {
                it[user] = uid
                it[category] = "fresh_predator_large"
                it[units] = 10L
            }
        }
        suspend fun recipes(auth: AuthResponse) = json.parseToJsonElement(client.get("$path/recipes") {
            androidClientHeaders()
            bearerAuth(auth.accessToken)
        }.bodyAsText()).jsonObject
        val workshop = recipes(player)
        val items = workshop.getValue("recipes").jsonArray
        assertEquals(24, items.size)
        assertEquals(12, workshop.getValue("categories").jsonArray.size)
        val recipe = items.single { it.jsonObject["code"]?.jsonPrimitive?.content == "maggot" }.jsonObject
        assertTrue(recipe.getValue("targets").jsonArray.isNotEmpty())
        val en = recipes(other).getValue("recipes").jsonArray.single { it.jsonObject["code"] == recipe["code"] }.jsonObject
        assertTrue(recipe["name"] != en["name"])
        val batch = recipe.getValue("batch").jsonObject
        val op = java.util.UUID.randomUUID()
        val body = """{"version":${workshop["version"]},"lureId":${batch["lureId"]},"batches":1,"operationId":"$op"}"""
        suspend fun post(action: String, auth: AuthResponse, payload: String) = client.post("$path/$action") {
            androidClientHeaders()
            bearerAuth(auth.accessToken)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(payload)
        }
        suspend fun book(key: String, who: AuthResponse = player) = json.parseToJsonElement(
            client.get("/api/fishing/book?page=$key") {
                androidClientHeaders()
                bearerAuth(who.accessToken)
            }.bodyAsText()).jsonObject
        assertEquals(12, book("keep").getValue("rows").jsonArray.size)
        val catalog = book("baits").getValue("rows").jsonArray.map { it.jsonObject }
        assertEquals(28, catalog.size)
        assertTrue(catalog.all { it["image"] != null && it["group"] != null && it["detail"] == null })
        assertEquals("Workshop", book("work", other).getValue("title").jsonPrimitive.content)
        val card = book("b.maggot")
        val locations = card.getValue("rows").jsonArray.map { it.jsonObject }
        assertEquals(book("waters").getValue("rows").jsonArray.size, locations.size)
        assertTrue(locations.all { it.getValue("target").jsonPrimitive.content.startsWith("w.") })
        val colors = locations.map { listOf("🟢", "🟡", "🔴").indexOf(it.getValue("label").jsonPrimitive.content.take(2)) }
        assertTrue(-1 !in colors)
        assertEquals(book("waters").getValue("rows").jsonArray.map { it.jsonObject["target"] }, locations.map { it["target"] })
        assertEquals(batch, book("r.${batch["lureId"]}").getValue("quote"))
        val fishPage = book("fish")
        assertEquals(listOf("Обычные", "Необычные", "Редкие", "Эпические", "Мифические", "Легендарные"),
            fishPage.getValue("filters").jsonArray.map { it.jsonObject.getValue("label").jsonPrimitive.content })
        val species = fishPage.getValue("rows").jsonArray.map { it.jsonObject }
        val names = species.map { it.getValue("label").jsonPrimitive.content }
        val ruffe = names.indexOfFirst { it.startsWith("Ёрш") }
        assertTrue(ruffe > 0 && names.take(ruffe).any { it.startsWith("А") } && names.drop(ruffe).any { it.startsWith("К") })
        val fishKey = species.first().getValue("target").jsonPrimitive.content
        val recommendations = book(fishKey).getValue("rows").jsonArray.map { it.jsonObject }
            .filter { it["target"]?.jsonPrimitive?.content?.startsWith("b.") == true }
        assertEquals(2, recommendations.size)
        assertTrue(recommendations.all { it["detail"]?.jsonPrimitive?.content.isNullOrEmpty() })
        for (section in listOf("waters", "fish")) {
            val first = book(section).getValue("rows").jsonArray.first().jsonObject
            assertTrue(book(first.getValue("target").jsonPrimitive.content).getValue("rows").jsonArray.isNotEmpty())
        }
        assertTrue(book("pick").getValue("rows").jsonArray.isNotEmpty())
        val lake = book("waters").getValue("rows").jsonArray.map { it.jsonObject }
            .single { it.getValue("label").jsonPrimitive.content == "Озеро лотосов" }
            .getValue("target").jsonPrimitive.content
        val localFish = book("$lake.fish").getValue("rows").jsonArray.map { it.jsonObject }
        assertTrue(localFish.all { it.getValue("caughtHere").jsonPrimitive.content == "false" })
        assertEquals(47, localFish.size)
        assertEquals(21, localFish.count { it.getValue("label").jsonPrimitive.content.startsWith("Рыбка золотая (") })
        assertTrue(localFish.all { it.getValue("target").jsonPrimitive.content.startsWith("f.") })
        assertEquals("Lotus Lake", book("$lake.fish", other).getValue("title").jsonPrimitive.content)
        val preview = post("preview", player, body)
        assertEquals(HttpStatusCode.OK, preview.status)
        assertEquals(batch, json.parseToJsonElement(preview.bodyAsText()))
        assertEquals(HttpStatusCode.BadRequest, post("execute", player, "{}").status)
        val denied = post("execute", other, body)
        assertEquals(HttpStatusCode.Conflict, denied.status)
        assertEquals("Not enough fish or coins.", json.parseToJsonElement(denied.bodyAsText()).jsonObject["message"]?.jsonPrimitive?.content)
        val done = post("execute", player, body)
        assertEquals(HttpStatusCode.OK, done.status)
        assertEquals(done.bodyAsText(), post("execute", player, body).bodyAsText())
        assertEquals("0", recipes(player).getValue("coins").jsonPrimitive.content)
        val failed = post("execute", player, body.replace(op.toString(), java.util.UUID.randomUUID().toString()))
        assertEquals(HttpStatusCode.Conflict, failed.status)
        assertEquals("Не хватает рыбы или монет.", json.parseToJsonElement(failed.bodyAsText()).jsonObject["message"]?.jsonPrimitive?.content)
    }

    @Test
    fun `planned casts give the client one timer but keep the species private`() = testApplication {
        val env = baitDatabase.configure(testEnv("planned-http")).copy(botToken = "test-bot-token", botName = "river_king_bot",
            devMode = false, baitFishingEnabled = true)
        application { installAuthTestModule(env) }
        val registration = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"planned.qa","password":"password123","language":"en"}""")
        }
        val token = json.decodeFromString<AuthResponse>(registration.bodyAsText()).accessToken
        suspend fun get(path: String) = json.parseToJsonElement(client.get(path) {
            androidClientHeaders()
            bearerAuth(token)
        }.bodyAsText()).jsonObject
        val me = get("/api/me")
        assertTrue(me.getValue("capabilities").jsonObject.getValue("serverBites").jsonPrimitive.boolean)
        val inventory = "/api/keepnet/inventory"
        assertEquals(HttpStatusCode.Unauthorized, client.get(inventory) { androidClientHeaders() }.status)
        val categories = get(inventory).getValue("categories").jsonArray.map { it.jsonObject }
        assertEquals(12, categories.map { it.getValue("category") }.distinct().size)
        assertTrue(categories.all { it.getValue("units").jsonPrimitive.content == "0" })
        assertTrue(categories.all { it.getValue("fishCount").jsonPrimitive.content == "0" })
        assertEquals(setOf("1", "2", "3"), categories.map { it.getValue("unitsPerCatch").jsonPrimitive.content }.toSet())
        val owner = me.getValue("id").jsonPrimitive.content.toLong()
        val other = registerPasswordUser(client, "keepnet.other", "password123").user.id
        transaction {
            for ((player, key, qty) in listOf(Triple(owner, "fresh_peaceful_small", 3L),
                Triple(owner, "salt_predator_large", 7L), Triple(other, "fresh_peaceful_small", 99L))) {
                KeepnetInventory.insert {
                    it[user] = player
                    it[category] = key
                    it[units] = qty
                }
            }
        }
        val filled = get("$inventory?userId=$other").getValue("categories").jsonArray
        assertEquals(12, filled.size)
        val amounts = filled.associate {
            it.jsonObject.getValue("category").jsonPrimitive.content to it.jsonObject.getValue("units").jsonPrimitive.content.toLong()
        }
        assertEquals(mapOf("fresh_peaceful_small" to 3L, "salt_predator_large" to 7L), amounts.filterValues { it > 0 })
        val lure = me.getValue("currentLureId")
        val item = me.getValue("lures").jsonArray.first { it.jsonObject["id"] == lure }.jsonObject
        assertEquals("basic", item.getValue("kind").jsonPrimitive.content)
        val prediction = get("/api/fishing/forecast?locationId=${me.getValue("locationId")}&lureId=$lure")
        assertEquals(item["code"], prediction["code"])
        assertEquals(item["displayName"], prediction["name"])
        assertEquals(HttpStatusCode.Conflict, client.post("/api/start-cast") {
            androidClientHeaders()
            bearerAuth(token)
        }.status)
        val response = client.post("/api/fishing/v2/start") {
            androidClientHeaders()
            bearerAuth(token)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"operationId":"${java.util.UUID.randomUUID()}","issuedAtMs":${System.currentTimeMillis()},"artHint":true}""")
        }
        val start = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val id = start.getValue("castId").jsonPrimitive.content
        val plan = start.getValue("result").jsonObject
        val wait = plan.getValue("waitSeconds").jsonPrimitive.content.toInt()
        if (plan.getValue("hasBite").jsonPrimitive.boolean) assertTrue(wait in 5..30) else assertEquals(30, wait)
        assertTrue(plan.keys.none { it in setOf("fishId", "fish", "rarity", "weight", "catchArtHint") })
        assertEquals(start["castId"], get("/api/me")["activeFishingCastId"])
        val recovered = get("/api/fishing/v2/$id").getValue("plan").jsonObject
        assertEquals(plan["hasBite"], recovered["hasBite"])
        assertEquals(plan["waitSeconds"], recovered["waitSeconds"])
        assertEquals(HttpStatusCode.Conflict, client.post("/api/fishing/v2/$id/abandon") {
            androidClientHeaders()
            bearerAuth(token)
        }.status)
    }

    @Test
    fun `durable fishing state and repeat start are private and stable`() = testApplication {
        val env = testEnv("durable-fishing-http").copy(botToken = "test-bot-token", botName = "river_king_bot", devMode = false)
        application { installAuthTestModule(env) }
        suspend fun register(login: String): String {
            val result = client.post("/api/auth/password/register") {
                androidClientHeaders()
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"login":"$login","password":"password123","language":"en"}""")
            }
            assertEquals(HttpStatusCode.OK, result.status)
            return json.decodeFromString<AuthResponse>(result.bodyAsText()).accessToken
        }
        val player = register("durable.qa")
        assertEquals(HttpStatusCode.NotFound, client.get("/api/keepnet/inventory") {
            androidClientHeaders()
            bearerAuth(player)
        }.status)
        val other = register("durable.other")
        val profile = client.get("/api/me") {
            androidClientHeaders()
            bearerAuth(player)
        }
        assertEquals(HttpStatusCode.OK, profile.status)
        val capabilities = json.parseToJsonElement(profile.bodyAsText()).jsonObject.getValue("capabilities").jsonObject
        assertTrue(capabilities.getValue("recoverFishing").jsonPrimitive.boolean)
        val operation = java.util.UUID.randomUUID()
        val issued = System.currentTimeMillis()
        suspend fun start(art: Boolean) = client.post("/api/fishing/v2/start") {
            androidClientHeaders()
            bearerAuth(player)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"operationId":"$operation","issuedAtMs":$issued,"artHint":$art}""")
        }
        val first = start(true)
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals("no-store", first.headers[HttpHeaders.CacheControl])
        val original = first.bodyAsText()
        val repeated = start(true)
        assertEquals(HttpStatusCode.OK, repeated.status)
        assertEquals(original, repeated.bodyAsText())
        assertEquals(HttpStatusCode.Conflict, start(false).status)
        val id = json.parseToJsonElement(original).jsonObject.getValue("castId").jsonPrimitive.content
        val mine = client.get("/api/fishing/v2/$id") { androidClientHeaders(); bearerAuth(player) }
        assertEquals(HttpStatusCode.OK, mine.status)
        assertEquals("no-store", mine.headers[HttpHeaders.CacheControl])
        val state = json.parseToJsonElement(mine.bodyAsText()).jsonObject
        assertEquals("waiting", state.getValue("phase").jsonPrimitive.content)
        assertEquals(null, state["result"])
        assertEquals(null, state["hook"])
        val denied = client.get("/api/fishing/v2/$id") { androidClientHeaders(); bearerAuth(other) }
        assertEquals(HttpStatusCode.NotFound, denied.status)
    }

    @Test
    fun `protected art revalidates legacy bytes without a shared cache`() = testApplication {
        val env = testEnv("asset-cache").copy(botToken = "test-bot-token", botName = "river_king_bot", devMode = false)
        application { installAuthTestModule(env) }
        val register = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"asset.qa","password":"password123","language":"en"}""")
        }
        assertEquals(HttpStatusCode.OK, register.status)
        val auth = json.decodeFromString<AuthResponse>(register.bodyAsText())
        val legacy = "/api/assets/backgrounds/pond.png"
        val first = client.get(legacy) { androidClientHeaders(); bearerAuth(auth.accessToken) }
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals("private, no-cache", first.headers[HttpHeaders.CacheControl])
        val tag = assertNotNull(first.headers[HttpHeaders.ETag])
        val second = client.get(legacy) {
            androidClientHeaders(); bearerAuth(auth.accessToken)
            header(HttpHeaders.IfNoneMatch, "W/$tag")
        }
        assertEquals(HttpStatusCode.NotModified, second.status)
        assertEquals(tag, second.headers[HttpHeaders.ETag])
        val unauthorized = client.get(legacy) {
            androidClientHeaders(); header(HttpHeaders.IfNoneMatch, tag)
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthorized.status)
        assertEquals("no-store", unauthorized.headers[HttpHeaders.CacheControl])
        val versioned = client.get("/api/assets/web-startup/backgrounds/pond-0849d0e92cc4.webp") {
            androidClientHeaders(); bearerAuth(auth.accessToken)
        }
        assertEquals(HttpStatusCode.OK, versioned.status)
        assertEquals("private, max-age=31536000, immutable", versioned.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `password auth uses shared me endpoint and refresh logout flow`() = testApplication {
        val env = testEnv("password-auth-routes").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val register = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"angler.one","password":"password123","language":"ru"}""")
        }
        assertEquals(HttpStatusCode.OK, register.status)
        val registered = json.decodeFromString<AuthResponse>(register.bodyAsText())
        assertEquals(true, registered.user.needsNickname)
        assertEquals("ru", registered.user.language)

        val login = client.post("/api/auth/password/login") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"angler.one","password":"password123"}""")
        }
        assertEquals(HttpStatusCode.OK, login.status)
        val loggedIn = json.decodeFromString<AuthResponse>(login.bodyAsText())
        assertEquals(registered.user.id, loggedIn.user.id)

        val meBeforeNickname = client.get("/api/me") {
            bearerAuth(loggedIn.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, meBeforeNickname.status)
        val meBeforeBody = json.parseToJsonElement(meBeforeNickname.bodyAsText()).jsonObject
        assertEquals(true, meBeforeBody.getValue("needsNickname").jsonPrimitive.boolean)

        val nickname = client.post("/api/nickname") {
            bearerAuth(loggedIn.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"nickname":"Captain River"}""")
        }
        assertEquals(HttpStatusCode.OK, nickname.status)

        val meAfterNickname = client.get("/api/me") {
            bearerAuth(loggedIn.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, meAfterNickname.status)
        val meAfterBody = json.parseToJsonElement(meAfterNickname.bodyAsText()).jsonObject
        assertEquals("Captain River", meAfterBody.getValue("username").jsonPrimitive.content)
        assertEquals(false, meAfterBody.getValue("needsNickname").jsonPrimitive.boolean)

        val logout = client.post("/api/auth/logout") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"refreshToken":"${loggedIn.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.NoContent, logout.status)

        val refreshAfterLogout = client.post("/api/auth/refresh") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"refreshToken":"${loggedIn.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshAfterLogout.status)
    }

    @Test
    fun `account deletion removes auth access and public deletion page accepts requests`() = testApplication {
        val env = testEnv("account-delete").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            publicBaseUrl = "https://riverking.example",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val registered = registerPasswordUser(client, "angler.delete", "password123")

        val delete = client.post("/api/account/delete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.NoContent, delete.status)

        val meAfterDelete = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.Unauthorized, meAfterDelete.status)

        val loginAfterDelete = client.post("/api/auth/password/login") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"angler.delete","password":"password123"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, loginAfterDelete.status)

        val refreshAfterDelete = client.post("/api/auth/refresh") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"refreshToken":"${registered.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshAfterDelete.status)

        val deletionPage = client.get("/account/delete")
        assertEquals(HttpStatusCode.OK, deletionPage.status)
        assertEquals(true, deletionPage.bodyAsText().contains("Delete a RiverKing account"))

        val request = client.post("/account/delete/request") {
            header(HttpHeaders.ContentType, ContentType.Application.FormUrlEncoded.toString())
            setBody(
                "login=${"angler.external".encodeURLParameter()}&" +
                    "provider=password&" +
                    "contact=${"angler@example.com".encodeURLParameter()}&" +
                    "note=${"Please remove my test profile".encodeURLParameter()}"
            )
        }
        assertEquals(HttpStatusCode.OK, request.status)
        assertEquals(true, request.bodyAsText().contains("Deletion request submitted"))
    }

    @Test
    fun `closed bait start removes the old keyboard before the launch button`() = testApplication {
        val env = baitDatabase.configure(testEnv("closed-start")).copy(
            botToken = "fake", telegramWebhookSecret = "fixture", publicBaseUrl = "https://staging.example.test",
            baitFishingEnabled = true, baitTesterIds = setOf(777L),
        )
        val replies = mutableListOf<JsonObject>()
        externalServices {
            hosts("https://api.telegram.org") {
                routing {
                    post("/botfake/sendMessage") {
                        val params = call.receiveParameters()
                        replies += json.parseToJsonElement(requireNotNull(params["reply_markup"])).jsonObject
                        call.respondText("""{"ok":true}""")
                    }
                }
            }
        }
        val bot = TelegramBot("fake", client)
        application {
            installAuthTestModule(env)
            botRoutes(env, bot)
        }
        suspend fun start(sender: Long, chat: Long, command: String) {
            val response = client.post("/bot") {
                header("X-Telegram-Bot-Api-Secret-Token", env.telegramWebhookSecret)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"message":{"message_id":1,"from":{"id":$sender},"chat":{"id":$chat},"text":"$command"}}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        }
        start(778, 778, "/start")
        start(777, -10, "/start")
        assertTrue(replies.isEmpty())
        start(777, 777, "/start")
        assertEquals(2, replies.size)
        assertTrue(replies.first().getValue("remove_keyboard").jsonPrimitive.boolean)
        val button = replies.last().getValue("inline_keyboard").jsonArray.single().jsonArray.single().jsonObject
        assertEquals("${env.publicBaseUrl}/app", button.getValue("web_app").jsonObject.getValue("url").jsonPrimitive.content)
        start(777, 777, "/startapp")
        assertEquals(3, replies.size)
        assertTrue("inline_keyboard" in replies.last())
    }

    @Test
    fun `closed Android pairing is private single use and revoked with tester access`() = testApplication {
        val testers = mutableSetOf(777L)
        val env = baitDatabase.configure(testEnv("closed-android")).copy(
            botToken = "fake", telegramWebhookSecret = "fixture", devMode = false,
            baitFishingEnabled = true, baitTesterIds = testers,
        )
        val codes = mutableListOf<String>()
        externalServices {
            hosts("https://api.telegram.org") {
                routing {
                    post("/botfake/sendMessage") {
                        val markup = json.parseToJsonElement(requireNotNull(call.receiveParameters()["reply_markup"])).jsonObject
                        val button = markup.getValue("inline_keyboard").jsonArray.single().jsonArray.single().jsonObject
                        codes += button.getValue("copy_text").jsonObject.getValue("text").jsonPrimitive.content
                        call.respondText("""{"ok":true}""")
                    }
                }
            }
        }
        val bot = TelegramBot("fake", client)
        application {
            installAuthTestModule(env)
            botRoutes(env, bot)
        }
        suspend fun requestCode(sender: Long, chat: Long) = client.post("/bot") {
            header("X-Telegram-Bot-Api-Secret-Token", env.telegramWebhookSecret)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"message":{"message_id":1,"from":{"id":$sender},"chat":{"id":$chat},"text":"/start hdc_android"}}""")
        }
        suspend fun exchange(code: String, action: String = "session") = client.post("/api/auth/telegram?android=$action") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"refreshToken":"$code"}""")
        }
        requestCode(778, 778)
        requestCode(777, -42)
        assertTrue(codes.isEmpty())
        requestCode(777, 777)
        val code = codes.single()
        val first = json.decodeFromString<AuthResponse>(exchange(code).bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, exchange(code).status)
        val session = json.decodeFromString<AuthResponse>(exchange(first.refreshToken).bodyAsText())
        suspend fun me() = client.get("/api/me") { androidClientHeaders(); bearerAuth(session.accessToken) }
        assertEquals(HttpStatusCode.OK, me().status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/create-invoice") {
            androidClientHeaders()
            bearerAuth(session.accessToken)
        }.status)
        requestCode(777, 777)
        testers.clear()
        assertEquals(HttpStatusCode.Unauthorized, me().status)
        assertEquals(HttpStatusCode.Unauthorized, exchange(session.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, exchange(codes.last()).status)
        testers.add(777L)
        assertEquals(HttpStatusCode.NoContent, exchange(session.refreshToken, "logout").status)
        assertEquals(HttpStatusCode.Unauthorized, exchange(session.refreshToken).status)
    }

    @Test
    fun `closed bait admin token only opens admin app routes`() = testApplication {
        val env = baitDatabase.configure(testEnv("closed-admin")).copy(
            devMode = false, baitFishingEnabled = true, baitTesterIds = setOf(777L), adminApiToken = "fixture-test-admin",
        )
        application {
            installAuthTestModule(env)
            adminApiRoutes(env)
        }
        suspend fun catalog(token: String?) = client.get("/api/admin/catalog") {
            androidClientHeaders()
            if (token != null) bearerAuth(token)
        }
        assertEquals(HttpStatusCode.Unauthorized, catalog(null).status)
        assertEquals(HttpStatusCode.Unauthorized, catalog("wrong").status)
        assertEquals(HttpStatusCode.OK, catalog(env.adminApiToken).status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/me") {
            androidClientHeaders()
            bearerAuth(env.adminApiToken)
        }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/admin/gameplay-bots/sessions") {
            androidClientHeaders()
            bearerAuth(env.adminApiToken)
        }.status)
    }

    @Test
    fun `closed bait test admits only listed Telegram ids and grants the starter balance once`() = testApplication {
        val env = baitDatabase.configure(testEnv("closed-bait")).copy(
            botToken = "telegram-test-token", devMode = false, baitFishingEnabled = true, baitTesterIds = setOf(777L, 778L)
        )
        application { installAuthTestModule(env) }
        suspend fun login(id: Long) = client.post("/api/auth/telegram?profile=1") {
            header("Telegram-Init-Data", signedTelegramInitData(env.botToken, """{"id":$id,"first_name":"Test"}"""))
        }
        assertEquals(HttpStatusCode.Forbidden, login(779).status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/me").status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/auth/password/register").status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/create-invoice").status)
        for (id in env.baitTesterIds!!) {
            val response = login(id)
            val profile = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val cookie = assertNotNull(response.headers[HttpHeaders.SetCookie]).substringBefore(';')
            val shop = client.get("/api/shop") { header(HttpHeaders.Cookie, cookie) }
            assertEquals(HttpStatusCode.OK, shop.status)
            assertTrue(!shop.bodyAsText().contains("autofish"))
            assertEquals("100000", profile.getValue("coins").jsonPrimitive.content)
            assertEquals(0.0, profile.getValue("capabilities").jsonObject.getValue("clubCreateMinKg").jsonPrimitive.content.toDouble())
            if (id == 778L) {
                val created = client.post("/api/club/create") {
                    header(HttpHeaders.Cookie, cookie)
                    header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    setBody("""{"name":"Heron"}""")
                }
                assertEquals(HttpStatusCode.OK, created.status)
                assertEquals(99000L, transaction { Users.selectAll().where { Users.tgId eq id }.single()[Users.coins] })
            }
            assertEquals(false, profile.getValue("autoFish").jsonPrimitive.boolean)
            val locations = profile.getValue("locations").jsonArray
            assertTrue(locations.size > 1 && locations.all { it.jsonObject.getValue("unlocked").jsonPrimitive.boolean })
        }
        transaction {
            assertEquals(2L, Users.selectAll().count())
            Users.update({ Users.tgId eq 777L }) { it[coins] = 123L }
        }
        val fishing = FishingService()
        fishing.buyPackage(fishing.ensureUserByTgId(777L), "autofish")
        val again = json.parseToJsonElement(login(777).bodyAsText()).jsonObject
        assertEquals(false, again.getValue("autoFish").jsonPrimitive.boolean)
        assertEquals("123", again.getValue("coins").jsonPrimitive.content)
    }

    @Test
    fun `telegram auth stores shared user session cookie`() = testApplication {
        val env = testEnv("telegram-auth-routes").copy(
            botToken = "telegram-test-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val initData = signedTelegramInitData(
            botToken = env.botToken,
            userJson = """
                {"id":777,"first_name":"River","last_name":"King","username":"riverking","language_code":"ru"}
            """.trimIndent(),
        )

        val authResponse = client.post("/api/auth/telegram") {
            header("Telegram-Init-Data", initData)
        }
        assertEquals(HttpStatusCode.OK, authResponse.status)

        val sessionCookie = authResponse.headers[HttpHeaders.SetCookie]
        assertNotNull(sessionCookie)

        val me = client.get("/api/me") {
            header(HttpHeaders.Cookie, sessionCookie.substringBefore(';'))
        }
        assertEquals(HttpStatusCode.OK, me.status)
        val meBody = json.parseToJsonElement(me.bodyAsText()).jsonObject
        assertEquals("ru", meBody.getValue("language").jsonPrimitive.content)
        assertEquals(false, meBody.getValue("needsNickname").jsonPrimitive.boolean)
    }

    @Test
    fun `telegram startup returns the same private profile as me`() = testApplication {
        val env = testEnv("telegram-startup-profile").copy(botToken = "telegram-test-token", devMode = false)
        application { installAuthTestModule(env) }
        val initData = signedTelegramInitData(env.botToken, """{"id":879,"first_name":"Test"}""")
        val startup = client.post("/api/auth/telegram?profile=1") { header("Telegram-Init-Data", initData) }
        assertEquals(HttpStatusCode.OK, startup.status)
        assertEquals("no-store", startup.headers[HttpHeaders.CacheControl])
        val cookie = assertNotNull(startup.headers[HttpHeaders.SetCookie]).substringBefore(';')
        val me = client.get("/api/me") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.OK, me.status)
        assertEquals(json.parseToJsonElement(me.bodyAsText()), json.parseToJsonElement(startup.bodyAsText()))
        val invalid = client.post("/api/auth/telegram?profile=1") {
            header(HttpHeaders.Cookie, cookie)
            header("Telegram-Init-Data", "invalid")
        }
        assertEquals(HttpStatusCode.Unauthorized, invalid.status)
    }

    @Test
    fun `mini app can abandon an unfinished cast and start again`() = testApplication {
        val env = testEnv("mini-app-abandon-cast").copy(botToken = "telegram-test-token", devMode = false)
        application { installAuthTestModule(env) }
        suspend fun signIn(telegramId: Int) = client.post("/api/auth/telegram?profile=1") {
            header("Telegram-Init-Data", signedTelegramInitData(env.botToken, """{"id":$telegramId,"first_name":"Angler"}"""))
        }
        val startup = signIn(879)
        val cookie = assertNotNull(startup.headers[HttpHeaders.SetCookie]).substringBefore(';')
        val stranger = assertNotNull(signIn(880).headers[HttpHeaders.SetCookie]).substringBefore(';')
        suspend fun profile() = json.parseToJsonElement(client.get("/api/me") {
            header(HttpHeaders.Cookie, cookie)
        }.bodyAsText()).jsonObject
        suspend fun start(): String {
            val response = client.post("/api/fishing/v2/start") {
                header(HttpHeaders.Cookie, cookie)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"operationId":"${java.util.UUID.randomUUID()}","issuedAtMs":${System.currentTimeMillis()}}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            return json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("castId").jsonPrimitive.content
        }
        suspend fun abandon(id: String, session: String = cookie) = client.post("/api/fishing/v2/$id/abandon") {
            header(HttpHeaders.Cookie, session)
        }
        val initial = profile()
        val userId = initial.getValue("id").jsonPrimitive.content.toLong()
        val fishing = FishingService()
        val quantity = fishing.listLures(userId).sumOf { it.qty }
        val cast = start()
        assertEquals(cast, json.parseToJsonElement(signIn(879).bodyAsText()).jsonObject.getValue("activeFishingCastId").jsonPrimitive.content)
        assertEquals(HttpStatusCode.NoContent, abandon(cast, stranger).status)
        assertEquals(cast, profile().getValue("activeFishingCastId").jsonPrimitive.content)
        assertEquals(HttpStatusCode.NoContent, abandon(cast).status)
        assertEquals(HttpStatusCode.NoContent, abandon(cast).status)
        assertTrue(profile()["activeFishingCastId"].let { it == null || it.toString() == "null" })
        assertEquals(quantity, fishing.listLures(userId).sumOf { it.qty })

        val next = start()
        assertEquals(HttpStatusCode.NoContent, abandon(cast).status)
        assertEquals(next, profile().getValue("activeFishingCastId").jsonPrimitive.content)
        transaction { Users.update({ Users.id eq userId }) { it[autoFishUntil] = Instant.now().plusSeconds(60) } }
        val hook = client.post("/api/fishing/v2/$next/hook") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"wait":10,"reaction":0.2}""")
        }
        assertEquals(true, json.parseToJsonElement(hook.bodyAsText()).jsonObject.getValue("success").jsonPrimitive.boolean)
        assertEquals(HttpStatusCode.NoContent, abandon(next).status)
        assertEquals(quantity - 1, fishing.listLures(userId).sumOf { it.qty })
        val finish = client.post("/api/fishing/v2/$next/finish") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"wait":10,"reaction":0.2,"success":true}""")
        }
        assertEquals(HttpStatusCode.Conflict, finish.status)
        start()
    }

    @Test
    fun `telegram auth rejects invalid hash even when third party signature is present`() = testApplication {
        val env = testEnv("telegram-invalid-signature").copy(
            botToken = "telegram-test-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val initData = signedTelegramInitData(
            botToken = env.botToken,
            userJson = """{"id":778,"first_name":"River"}""",
        ).replace(Regex("hash=[^&]+"), "hash=invalid") + "&signature=untrusted"
        val response = client.post("/api/auth/telegram") {
            header("Telegram-Init-Data", initData)
        }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(null, response.headers[HttpHeaders.SetCookie])
    }

    @Test
    fun `android referral and play purchase contracts expose mobile fields`() = testApplication {
        val env = testEnv("android-referral-play").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            publicBaseUrl = "https://riverking.example",
            devMode = false,
        )
        application {
            installAuthTestModule(
                env,
                playPurchaseVerifier = FakePlayPurchaseVerifier(
                    purchased = mapOf(
                        "play-token-1" to verifiedPurchase(
                            productId = "fresh_topup_s",
                            accountId = "1",
                            orderId = "gpa.1-1-1-1",
                        )
                    )
                )
            )
        }

        val registered = registerPasswordUser(client, "angler.mobile", "password123")

        val referrals = client.get("/api/referrals") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, referrals.status)
        val referralBody = json.decodeFromString<ReferralResponse>(referrals.bodyAsText())
        assertEquals(true, referralBody.link.startsWith("https://t.me/"))
        assertEquals(referralBody.link, referralBody.telegramLink)
        assertEquals(true, referralBody.androidShareText.isNotBlank())
        assertEquals("https://riverking.example", referralBody.webFallbackLink)

        val purchase = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-1","orderId":"play-order-1"}""")
        }
        assertEquals(HttpStatusCode.OK, purchase.status)

        val duplicate = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-1","orderId":"play-order-1"}""")
        }
        assertEquals(HttpStatusCode.Conflict, duplicate.status)
    }

    @Test
    fun `android update endpoint returns install targets and guard blocks stale mobile builds`() = testApplication {
        val env = testEnv("android-update-policy").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            publicBaseUrl = "https://riverking.example",
            itchProjectUrl = "https://itch.example/riverking",
            playStoreUrl = "https://play.example/riverking",
            androidDirectDownloadUrl = "https://itch.example/downloads/riverking.apk",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val directUpdate = client.get("/api/mobile/update") {
            androidClientHeaders(versionCode = 0, channel = AndroidUpdateService.CHANNEL_DIRECT)
            header(HttpHeaders.AcceptLanguage, "ru-RU,ru;q=0.9")
        }
        assertEquals(HttpStatusCode.OK, directUpdate.status)
        val directBody = json.decodeFromString<UpdateResponse>(directUpdate.bodyAsText())
        val policy = json.parseToJsonElement(
            checkNotNull(javaClass.classLoader.getResource("android-update-policy.json")).readText()
        ).jsonObject
        assertEquals(AndroidUpdateService.STATUS_UPDATE_REQUIRED, directBody.status)
        assertEquals(true, directBody.mandatory)
        assertEquals(policy.getValue("latestVersionCode").jsonPrimitive.content.toInt(), directBody.latestVersionCode)
        assertEquals(policy.getValue("latestVersionName").jsonPrimitive.content, directBody.latestVersionName)
        assertEquals(policy.getValue("minSupportedVersionCode").jsonPrimitive.content.toInt(), directBody.minSupportedVersionCode)
        assertEquals(AndroidUpdateService.INSTALL_MODE_DOWNLOAD_APK, directBody.installMode)
        assertEquals("https://itch.example/downloads/riverking.apk", directBody.installUrl)
        assertEquals("https://itch.example/riverking", directBody.fallbackUrl)
        val russianReleaseNotes = policy.getValue("releaseNotes").jsonObject.getValue("ru").jsonArray
        assertEquals(russianReleaseNotes.map { it.jsonPrimitive.content }, directBody.releaseNotes)

        val playUpdate = client.get("/api/mobile/update") {
            androidClientHeaders(versionCode = 0, channel = AndroidUpdateService.CHANNEL_PLAY)
        }
        val playBody = json.decodeFromString<UpdateResponse>(playUpdate.bodyAsText())
        assertEquals(AndroidUpdateService.INSTALL_MODE_EXTERNAL, playBody.installMode)
        assertEquals("https://play.example/riverking", playBody.installUrl)

        val legacyRegister = client.post("/api/auth/password/register") {
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"angler.stale","password":"password123","language":"en"}""")
        }
        assertEquals(HttpStatusCode.UpgradeRequired, legacyRegister.status)

        val registered = registerPasswordUser(client, "angler.current", "password123")
        val staleProfile = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders(versionCode = directBody.minSupportedVersionCode - 1, versionName = "0.4.14")
        }
        assertEquals(HttpStatusCode.UpgradeRequired, staleProfile.status)

        val currentProfile = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, currentProfile.status)
    }

    @Test
    fun `mandatory player update preserves the admin minimum and admin authentication`() = testApplication {
        val env = testEnv("separate-android-update-floor").copy(adminApiToken = "fixture-admin-token")
        application {
            installAuthTestModule(env)
            adminApiRoutes(env)
        }

        val authorizedAdmin = client.get("/api/admin/catalog") {
            androidClientHeaders(versionCode = 18)
            bearerAuth(env.adminApiToken)
        }
        assertEquals(HttpStatusCode.OK, authorizedAdmin.status)

        val unauthenticatedAdmin = client.get("/api/admin/catalog") {
            androidClientHeaders(versionCode = 18)
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthenticatedAdmin.status)

        val unsupportedAdmin = client.get("/api/admin/catalog") {
            androidClientHeaders(versionCode = 3)
            bearerAuth(env.adminApiToken)
        }
        assertEquals(HttpStatusCode.UpgradeRequired, unsupportedAdmin.status)
    }

    @Test
    fun `current tournament route returns tournament created with admin timestamp payload`() = testApplication {
        val env = testEnv("admin-created-current-tournament").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }
        val registered = registerPasswordUser(client, "angler.admin.tournament", "password123", language = "ru")
        val now = Instant.now()
        val tournamentId = TournamentService().createTournament(
            nameRu = "тест",
            nameEn = "test",
            start = Instant.ofEpochMilli(now.minusSeconds(3_600).toEpochMilli()),
            end = Instant.ofEpochMilli(now.plusSeconds(3_600).toEpochMilli()),
            fish = "Карась",
            location = null,
            metric = "largest",
            prizePlaces = 5,
            prizes = """[{"pack":"coins","qty":1500,"coins":1500},{"pack":"autofish_week","qty":2},{"pack":"autofish"},{"pack":"fresh_topup_s","qty":2},{"pack":"bundle_pro"}]""",
        )

        val current = client.get("/api/tournament/current") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }

        assertEquals(HttpStatusCode.OK, current.status)
        assertEquals("private, no-cache", current.headers[HttpHeaders.CacheControl])
        val etag = assertNotNull(current.headers[HttpHeaders.ETag])
        val revalidated = client.get("/api/tournament/current") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.IfNoneMatch, etag)
        }
        assertEquals(HttpStatusCode.NotModified, revalidated.status)
        assertEquals(etag, revalidated.headers[HttpHeaders.ETag])
        val body = json.parseToJsonElement(current.bodyAsText()).jsonObject
        val tournament = body.getValue("tournament").jsonObject
        assertEquals(tournamentId, tournament.getValue("id").jsonPrimitive.content.toLong())
        assertEquals("тест", tournament.getValue("name").jsonPrimitive.content)
        assertEquals("Карась", tournament.getValue("fish").jsonPrimitive.content)
    }

    @Test
    fun `current event board revalidates unchanged standings with an etag`() = testApplication {
        val env = testEnv("event-board-etag").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            publicBaseUrl = "https://riverking.example",
            devMode = false,
        )
        application { installAuthTestModule(env) }
        val registered = registerPasswordUser(client, "angler.event.etag", "password123", language = "en")
        createCurrentSpecialEvent()

        val first = client.get("/api/events/current") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals("private, no-cache", first.headers[HttpHeaders.CacheControl])
        val etag = assertNotNull(first.headers[HttpHeaders.ETag])

        val second = client.get("/api/events/current") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.IfNoneMatch, etag)
        }
        assertEquals(HttpStatusCode.NotModified, second.status)
        assertEquals(etag, second.headers[HttpHeaders.ETag])

        val stale = client.get("/api/events/current") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.IfNoneMatch, "\"not-the-current-board\"")
        }
        assertEquals(HttpStatusCode.OK, stale.status)
        assertEquals(etag, stale.headers[HttpHeaders.ETag])
        assertTrue(stale.bodyAsText().contains("\"event\""))
    }

    @Test
    fun `Heron Island opens at midnight and restores regular fishing when it ends`() = testApplication {
        val env = testEnv("heron-island-event").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        val january = readEventManifest("2027-01-heron-island/event.json")
        val december = readEventManifest("2026-12-japan/tasaki-kannon/event.json")
        val start = Instant.parse(january.getValue("start").jsonPrimitive.content)
        val end = Instant.parse(january.getValue("end").jsonPrimitive.content)
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"), start)
        assertEquals(Instant.parse("2027-02-01T00:00:00Z"), end)
        val clock = object : Clock() {
            @Volatile var now = start.minusMillis(1)
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
            override fun instant(): Instant = now
        }
        application {
            installAuthTestModule(env, clock = clock)
            adminApiRoutes(env)
        }
        val player = registerPasswordUser(client, "angler.heron", "password123", language = "ru")
        val catalog = client.get("/api/admin/catalog") {
            bearerAuth(env.adminApiToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, catalog.status)
        val fishByLabel = json.parseToJsonElement(catalog.bodyAsText()).jsonObject.getValue("eventFish").jsonArray
            .map { it.jsonObject }
            .associate { it.getValue("label").jsonPrimitive.content to it.getValue("id").jsonPrimitive.content.toLong() }

        suspend fun importEvent(manifest: JsonObject): Long {
            val payload = buildJsonObject {
                listOf("nameRu", "nameEn", "imagePath").forEach { put(it, manifest.getValue(it)) }
                put("castZone", manifest["castZone"] ?: JsonNull)
                put("startTime", Instant.parse(manifest.getValue("start").jsonPrimitive.content).toEpochMilli())
                put("endTime", Instant.parse(manifest.getValue("end").jsonPrimitive.content).toEpochMilli())
                put("fish", buildJsonArray {
                    manifest.getValue("fish").jsonArray.forEach { item ->
                        val fish = item.jsonObject
                        val label = "${fish.getValue("name").jsonPrimitive.content} (${fish.getValue("rarity").jsonPrimitive.content})"
                        add(buildJsonObject {
                            put("fishId", fishByLabel.getValue(label))
                            put("weight", fish.getValue("weight"))
                        })
                    }
                })
                for (category in listOf("weightPrizes", "countPrizes", "fishPrizes")) {
                    val prizes = manifest.getValue(category).jsonObject
                    put(category, buildJsonObject {
                        put("prizePlaces", prizes.getValue("prizePlaces"))
                        put("prizesJson", prizes.getValue("prizes").toString())
                    })
                }
            }
            val response = client.post("/api/admin/events") {
                bearerAuth(env.adminApiToken)
                androidClientHeaders()
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(payload.toString())
            }
            val body = response.bodyAsText()
            assertEquals(HttpStatusCode.Created, response.status, body)
            return json.parseToJsonElement(body).jsonObject.getValue("id").jsonPrimitive.content.toLong()
        }

        val decemberId = importEvent(december)
        val januaryId = importEvent(january)
        val januaryFish = january.getValue("fish").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(37, januaryFish.size)
        assertEquals(januaryFish.size, SpecialEventService().fishSpecs(januaryId).size)
        val newFish = mapOf(
            "Талассома лунная" to "common",
            "Рыба-носорог однорогая" to "uncommon",
            "Рыба-ёж длинноиглая" to "uncommon",
            "Летрин звёздчатый" to "rare",
            "Луциан трёхполосый" to "epic",
            "Групер гигантский" to "mythic",
            "Акула-молот гигантская" to "legendary",
        )
        assertTrue(januaryFish.containsAll(newFish.keys))
        newFish.forEach { (name, rarity) ->
            assertNotNull(generateCatchImage(
                fishInternalName = name,
                locationInternalName = "Остров Херон",
                displayFishName = name,
                weightKg = 1.0,
                rarity = rarity,
                lang = "ru",
            ), name)
        }
        suspend fun getPlayer(path: String) = client.get(path) {
            bearerAuth(player.accessToken)
            androidClientHeaders()
        }
        suspend fun postPlayer(path: String, payload: String? = null) = client.post(path) {
            bearerAuth(player.accessToken)
            androidClientHeaders()
            if (payload != null) {
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(payload)
            }
        }
        suspend fun eventId(path: String): Long {
            val response = getPlayer(path)
            assertEquals(HttpStatusCode.OK, response.status)
            return json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("event").jsonObject
                .getValue("id").jsonPrimitive.content.toLong()
        }

        assertEquals(decemberId, eventId("/api/events/current"))
        suspend fun eventArchiveFlags() = json.parseToJsonElement(
            getPlayer("/api/guide/event-locations").bodyAsText()
        ).jsonObject.getValue("locations").jsonArray.map { it.jsonObject.getValue("isPastEvent").jsonPrimitive.boolean }
        assertEquals(listOf(false), eventArchiveFlags())
        val fishing = FishingService(clock)
        fishing.addCoins(player.user.id, ClubService.CREATE_COST_COINS.toInt())
        addProgressWeight(player.user.id, ClubService.MIN_CREATE_WEIGHT_KG + 25.0)
        ClubService().createClub(player.user.id, "Heron Test Club")

        clock.now = start
        assertEquals(listOf(false, true), eventArchiveFlags())
        assertEquals(januaryId, eventId("/api/events/current"))
        assertEquals(decemberId, eventId("/api/events/previous"))
        val decemberLocation = assertNotNull(SpecialEventService().eventLocationId(decemberId))
        assertEquals(HttpStatusCode.Forbidden, postPlayer("/api/location/$decemberLocation").status)
        val profile = json.parseToJsonElement(getPlayer("/api/me").bodyAsText()).jsonObject
        val locations = profile.getValue("locations").jsonArray.map { it.jsonObject }
        val eventLocation = locations.first()
        val regularLocation = locations.first {
            it["isEvent"]?.jsonPrimitive?.boolean != true && it.getValue("unlocked").jsonPrimitive.boolean
        }
        assertEquals(januaryId, eventLocation.getValue("eventId").jsonPrimitive.content.toLong())
        assertEquals("Остров Херон", eventLocation.getValue("name").jsonPrimitive.content)
        val background = client.get("/event-assets/heron_island.png")
        assertEquals(HttpStatusCode.OK, background.status)
        assertEquals(ContentType.Image.PNG.toString(), background.headers[HttpHeaders.ContentType])
        val locationId = eventLocation.getValue("id").jsonPrimitive.content.toLong()
        assertEquals(HttpStatusCode.NoContent, postPlayer("/api/location/$locationId").status)
        assertEquals(HttpStatusCode.OK, postPlayer("/api/start-cast").status)
        val hook = postPlayer("/api/hook", """{"wait":10,"reaction":0.0}""")
        assertEquals(HttpStatusCode.OK, hook.status)
        assertTrue(json.parseToJsonElement(hook.bodyAsText()).jsonObject.getValue("success").jsonPrimitive.boolean)
        val catch = postPlayer("/api/cast", """{"wait":10,"reaction":0.0,"success":true}""")
        assertEquals(HttpStatusCode.OK, catch.status)
        val fish = json.parseToJsonElement(catch.bodyAsText()).jsonObject.getValue("catch").jsonObject
        assertTrue(fish.getValue("fish").jsonPrimitive.content in januaryFish)
        assertEquals("Остров Херон", fish.getValue("location").jsonPrimitive.content)
        val catchId = fish.getValue("id").jsonPrimitive.content.toLong()
        val card = getPlayer("/api/catches/$catchId/card")
        assertEquals(HttpStatusCode.OK, card.status)
        assertEquals(ContentType.Image.PNG.toString(), card.headers[HttpHeaders.ContentType])
        assertEquals("Остров Херон", SpecialEventService().leaderboard(januaryId, player.user.id)?.event?.nameRu)
        assertEquals(catchId, SpecialEventService().leaderboard(januaryId, player.user.id)?.mineFish?.catchId)

        clock.now = end
        assertEquals(listOf(true, true), eventArchiveFlags())
        assertEquals(HttpStatusCode.NoContent, getPlayer("/api/events/current").status)
        assertEquals(januaryId, eventId("/api/events/previous"))
        assertEquals(HttpStatusCode.Forbidden, postPlayer("/api/location/$locationId").status)
        val restoredProfile = json.parseToJsonElement(getPlayer("/api/me").bodyAsText()).jsonObject
        assertEquals(regularLocation.getValue("id"), restoredProfile.getValue("locationId"))
        assertEquals(HttpStatusCode.OK, postPlayer("/api/start-cast").status)
    }

    @Test
    fun `me shows event location locked until user joins a club`() = testApplication {
        val env = testEnv("event-location-in-me").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            publicBaseUrl = "https://riverking.example",
            devMode = false,
        )
        application { installAuthTestModule(env) }
        val registered = registerPasswordUser(client, "angler.event.location", "password123")
        val eventId = createCurrentSpecialEvent()
        createFutureSpecialEvent()

        val withoutClub = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, withoutClub.status)
        val withoutClubBody = json.parseToJsonElement(withoutClub.bodyAsText()).jsonObject
        val lockedEventLocation = withoutClubBody.getValue("locations").jsonArray.first().jsonObject
        val selectedRegularLocationId = withoutClubBody.getValue("locationId").jsonPrimitive.content.toLong()
        assertEquals(eventId, lockedEventLocation.getValue("eventId").jsonPrimitive.content.toLong())
        assertEquals(true, lockedEventLocation.getValue("isEvent").jsonPrimitive.boolean)
        assertEquals(false, lockedEventLocation.getValue("unlocked").jsonPrimitive.boolean)
        assertTrue(lockedEventLocation.getValue("lockedReason").jsonPrimitive.content.contains("Join a club"))

        val fishing = FishingService()
        fishing.addCoins(registered.user.id, ClubService.CREATE_COST_COINS.toInt())
        addProgressWeight(registered.user.id, ClubService.MIN_CREATE_WEIGHT_KG + 25.0)
        ClubService().createClub(registered.user.id, "Event Club")

        val withClub = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, withClub.status)
        val withClubBody = json.parseToJsonElement(withClub.bodyAsText()).jsonObject
        val unlockedEventLocation = withClubBody.getValue("locations").jsonArray.first().jsonObject
        assertEquals(eventId, unlockedEventLocation.getValue("eventId").jsonPrimitive.content.toLong())
        assertEquals(true, unlockedEventLocation.getValue("isEvent").jsonPrimitive.boolean)
        assertEquals(true, unlockedEventLocation.getValue("unlocked").jsonPrimitive.boolean)
        assertEquals(selectedRegularLocationId, withClubBody.getValue("locationId").jsonPrimitive.content.toLong())

        val eventGuide = client.get("/api/guide/event-locations?limit=10&offset=0") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, eventGuide.status)
        val eventGuideBody = json.parseToJsonElement(eventGuide.bodyAsText()).jsonObject
        val eventLocation = eventGuideBody.getValue("locations").jsonArray.single().jsonObject
        assertEquals(
            unlockedEventLocation.getValue("id").jsonPrimitive.content.toLong(),
            eventLocation.getValue("id").jsonPrimitive.content.toLong(),
        )
        assertEquals("https://riverking.example/event-assets/event-bay.webp", eventLocation.getValue("imageUrl").jsonPrimitive.content)
        assertEquals(true, eventLocation.getValue("isEvent").jsonPrimitive.boolean)
        assertEquals(false, eventGuideBody["hasMore"]?.jsonPrimitive?.boolean ?: false)
    }

    @Test
    fun `android play purchase completion rejects pending cancelled and mismatched store states`() = testApplication {
        val env = testEnv("android-referral-play-hardening").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application {
            installAuthTestModule(
                env,
                playPurchaseVerifier = FakePlayPurchaseVerifier(
                    purchased = mapOf(
                        "play-token-mismatch" to verifiedPurchase(
                            productId = "salt_boost_s",
                            accountId = "1",
                            orderId = "gpa.2-2-2-2",
                        ),
                        "play-token-wrong-user" to verifiedPurchase(
                            productId = "fresh_topup_s",
                            accountId = "999",
                            orderId = "gpa.3-3-3-3",
                        ),
                    ),
                    pending = setOf("play-token-pending"),
                    cancelled = setOf("play-token-cancelled"),
                )
            )
        }

        val registered = registerPasswordUser(client, "angler.hardened", "password123")

        val pending = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-pending"}""")
        }
        assertEquals(HttpStatusCode.Conflict, pending.status)

        val cancelled = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-cancelled"}""")
        }
        assertEquals(HttpStatusCode.Conflict, cancelled.status)

        val mismatch = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-mismatch"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, mismatch.status)

        val wrongUser = client.post("/api/shop/fresh_topup_s/play/complete") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"purchaseToken":"play-token-wrong-user"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, wrongUser.status)
    }

    @Test
    fun `android catch details and share card endpoints return localized catch payloads`() = testApplication {
        val env = testEnv("android-catch-card").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val registered = registerPasswordUser(client, "angler.catch", "password123")

        var hooked = false
        for (attempt in 1..5) {
            val start = client.post("/api/start-cast") {
                bearerAuth(registered.accessToken)
                androidClientHeaders()
            }
            assertEquals(HttpStatusCode.OK, start.status)

            val hook = client.post("/api/hook") {
                bearerAuth(registered.accessToken)
                androidClientHeaders()
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"wait":10,"reaction":0.6}""")
            }
            assertEquals(HttpStatusCode.OK, hook.status)
            val hookBody = json.parseToJsonElement(hook.bodyAsText()).jsonObject
            if (hookBody.getValue("success").jsonPrimitive.boolean) {
                val hookedFish = hookBody.getValue("hookedFish").jsonObject
                assertEquals(true, hookedFish.getValue("fish").jsonPrimitive.content.isNotBlank())
                assertEquals(true, hookedFish.getValue("location").jsonPrimitive.content.isNotBlank())
                assertEquals(true, hookedFish.getValue("rarity").jsonPrimitive.content.isNotBlank())
                assertEquals(true, hookedFish.getValue("weight").jsonPrimitive.content.toDouble() > 0.0)

                val challenge = hookBody.getValue("challenge").jsonObject
                val tapGoal = challenge.getValue("tapGoal").jsonPrimitive.content.toInt()
                val durationMs = challenge.getValue("durationMs").jsonPrimitive.content.toInt()
                val struggleIntensity = challenge.getValue("struggleIntensity").jsonPrimitive.content.toDouble()
                assertEquals(true, tapGoal >= 3)
                assertEquals(true, durationMs in setOf(5_000, 10_000, 15_000))
                assertEquals(true, struggleIntensity in 0.0..1.0)
                hooked = true
                break
            }
        }
        assertTrue(hooked)

        val cast = client.post("/api/cast") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"wait":10,"reaction":0.6,"success":true}""")
        }
        assertEquals(HttpStatusCode.OK, cast.status)
        val castBody = json.parseToJsonElement(cast.bodyAsText()).jsonObject
        val catchId = castBody.getValue("catch").jsonObject.getValue("id").jsonPrimitive.content.toLong()

        val details = client.get("/api/catches/$catchId") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, details.status)
        val detailsBody = json.parseToJsonElement(details.bodyAsText()).jsonObject
        assertEquals(true, detailsBody.getValue("fish").jsonPrimitive.content.isNotBlank())
        assertEquals(true, detailsBody.getValue("location").jsonPrimitive.content.isNotBlank())

        val card = client.get("/api/catches/$catchId/card") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, card.status)
        assertEquals(ContentType.Image.PNG.toString(), card.headers[HttpHeaders.ContentType])
        val bytes = card.body<ByteArray>()
        assertEquals(true, bytes.isNotEmpty())
    }

    @Test
    fun `profile reload during active cast does not clear cast`() = testApplication {
        val env = testEnv("active-cast-profile-reload").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }
        val registered = registerPasswordUser(client, "angler.active.cast", "password123")

        val start = client.post("/api/start-cast") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, start.status)

        val profile = client.get("/api/me") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, profile.status)

        val hook = client.post("/api/hook") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"wait":10,"reaction":5.0}""")
        }
        assertEquals(HttpStatusCode.OK, hook.status)
        val hookBody = json.parseToJsonElement(hook.bodyAsText()).jsonObject
        assertEquals(false, hookBody.getValue("success").jsonPrimitive.boolean)
    }

    @Test
    fun `quests api includes club section for members and non members`() = testApplication {
        val env = testEnv("quests-api-club-section").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val registered = registerPasswordUser(client, "angler.quests", "password123")

        val withoutClub = client.get("/api/quests") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, withoutClub.status)
        val withoutClubBody = json.parseToJsonElement(withoutClub.bodyAsText()).jsonObject
        val withoutClubSection = withoutClubBody.getValue("club").jsonObject
        assertEquals(false, withoutClubSection.getValue("available").jsonPrimitive.boolean)
        assertTrue(withoutClubSection.getValue("message").jsonPrimitive.content.contains("Join a club"))

        val fishing = FishingService()
        fishing.addCoins(registered.user.id, ClubService.CREATE_COST_COINS.toInt())
        addProgressWeight(registered.user.id, ClubService.MIN_CREATE_WEIGHT_KG + 25.0)
        ClubService().createClub(registered.user.id, "Quest Riders")

        val withClub = client.get("/api/quests") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, withClub.status)
        val withClubBody = json.parseToJsonElement(withClub.bodyAsText()).jsonObject
        val withClubSection = withClubBody.getValue("club").jsonObject
        assertEquals(true, withClubSection.getValue("available").jsonPrimitive.boolean)
        assertEquals(2, withClubSection.getValue("quests").jsonArray.size)
    }

    @Test
    fun `club api exposes weekly quest progress and member contribution fields`() = testApplication {
        val env = testEnv("club-api-quest-analytics").copy(
            botToken = "test-bot-token",
            botName = "river_king_bot",
            devMode = false,
        )
        application { installAuthTestModule(env) }

        val registered = registerPasswordUser(client, "angler.club.page", "password123")
        val fishing = FishingService()
        val clubs = ClubService()
        val clubQuests = ClubQuestService()

        fishing.addCoins(registered.user.id, ClubService.CREATE_COST_COINS.toInt())
        addProgressWeight(registered.user.id, ClubService.MIN_CREATE_WEIGHT_KG + 25.0)
        val clubId = clubs.createClub(registered.user.id, "Weekly View").id
        val partnerId = fishing.ensureUserByTgId(9_901L)
        clubs.joinClub(partnerId, clubId)

        val initial = client.get("/api/club") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, initial.status)
        val initialBody = json.parseToJsonElement(initial.bodyAsText()).jsonObject
        val currentQuestWeek = initialBody.getValue("currentQuestWeek").jsonObject
        val currentQuests = currentQuestWeek.getValue("quests").jsonArray
        assertEquals(2, currentQuests.size)

        val chosenCode = currentQuests.first().jsonObject.getValue("code").jsonPrimitive.content
        val scenario = clubQuestScenario(chosenCode)
        recordClubCatch(clubQuests, registered.user.id, scenario, currentClubWeekInstant(dayOffset = 1))

        val updated = client.get("/api/club") {
            bearerAuth(registered.accessToken)
            androidClientHeaders()
        }
        assertEquals(HttpStatusCode.OK, updated.status)
        val updatedBody = json.parseToJsonElement(updated.bodyAsText()).jsonObject
        val updatedQuest = updatedBody
            .getValue("currentQuestWeek")
            .jsonObject
            .getValue("quests")
            .jsonArray
            .map { it.jsonObject }
            .first { it.getValue("code").jsonPrimitive.content == chosenCode }

        assertEquals(true, updatedBody.containsKey("previousQuestWeek"))
        assertTrue(updatedQuest.getValue("progress").jsonPrimitive.content.toInt() >= 1)

        val members = updatedQuest.getValue("members").jsonArray.map { it.jsonObject }
        assertEquals(2, members.size)
        val currentUserProgress = members
            .first { it.getValue("userId").jsonPrimitive.content.toLong() == registered.user.id }
            .getValue("progress")
            .jsonPrimitive
            .content
            .toInt()
        assertTrue(currentUserProgress >= 1)
    }

    private fun Application.installAuthTestModule(
        env: Env,
        playPurchaseVerifier: PlayPurchaseVerifier? = null,
        clock: Clock = Clock.systemUTC(),
    ) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(DoubleReceive)
        installSessions(env)
        DB.init(env)
        apiRoutes(env, playPurchaseVerifier, clock = clock)
        publicPagesRoutes(env)
    }

    private fun readEventManifest(file: String): JsonObject =
        json.parseToJsonElement(Path.of("docs/events", file).toFile().readText()).jsonObject

    private suspend fun registerPasswordUser(
        client: io.ktor.client.HttpClient,
        login: String,
        password: String,
        language: String = "en",
    ): AuthResponse {
        val register = client.post("/api/auth/password/register") {
            androidClientHeaders()
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody("""{"login":"$login","password":"$password","language":"$language"}""")
        }
        assertEquals(HttpStatusCode.OK, register.status)
        return json.decodeFromString(register.bodyAsText())
    }

    private fun HttpRequestBuilder.androidClientHeaders(
        versionCode: Int = AndroidReleaseFixture.versionCode,
        versionName: String = AndroidReleaseFixture.versionName,
        channel: String = AndroidUpdateService.CHANNEL_DIRECT,
    ) {
        header(AndroidUpdateService.HEADER_PLATFORM, AndroidUpdateService.PLATFORM_ANDROID)
        header(AndroidUpdateService.HEADER_CHANNEL, channel)
        header(AndroidUpdateService.HEADER_VERSION_CODE, versionCode.toString())
        header(AndroidUpdateService.HEADER_VERSION_NAME, versionName)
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
        val secretKey = hmacSha256(
            key = "WebAppData".toByteArray(StandardCharsets.UTF_8),
            data = botToken.toByteArray(StandardCharsets.UTF_8),
        )
        val hash = hmacSha256(secretKey, dataCheckString.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val encodedParams = params.entries.joinToString("&") { (key, value) ->
            "${urlEncode(key)}=${urlEncode(value)}"
        }
        return "$encodedParams&hash=$hash"
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun addProgressWeight(userId: Long, weightKg: Double) {
        val (fishId, locationId) = transaction {
            val locationId = Locations.selectAll()
                .orderBy(Locations.id, SortOrder.ASC)
                .limit(1)
                .single()[Locations.id].value
            val fishId = Fish.selectAll()
                .orderBy(Fish.id, SortOrder.ASC)
                .limit(1)
                .single()[Fish.id].value
            fishId to locationId
        }
        transaction {
            Catches.insert {
                it[Catches.userId] = userId
                it[Catches.fishId] = fishId
                it[Catches.weight] = weightKg
                it[Catches.locationId] = locationId
                it[Catches.createdAt] = Instant.now()
                it[Catches.coins] = null
            }
        }
    }

    private fun createCurrentSpecialEvent(): Long {
        val fishId = transaction { Fish.select { Fish.name eq "Плотва" }.single()[Fish.id].value }
        val now = Instant.now()
        return SpecialEventService().createEvent(
            nameRu = "Ивентовая бухта",
            nameEn = "Event Bay",
            start = now.minusSeconds(3_600),
            end = now.plusSeconds(3_600),
            imagePath = "event-bay.webp",
            castZone = CastZoneDTO(
                points = listOf(
                    CastZonePointDTO(0.12, 0.42),
                    CastZonePointDTO(0.88, 0.42),
                    CastZonePointDTO(0.88, 0.78),
                    CastZonePointDTO(0.12, 0.78),
                ),
            ),
            fish = listOf(SpecialEventFishSpec(fishId, 1.0)),
            weightPrizes = SpecialEventPrizeConfig(0, "[]"),
            countPrizes = SpecialEventPrizeConfig(0, "[]"),
            fishPrizes = SpecialEventPrizeConfig(0, "[]"),
        )
    }

    private fun createFutureSpecialEvent(): Long {
        val fishId = transaction { Fish.select { Fish.name eq "Плотва" }.single()[Fish.id].value }
        val now = Instant.now()
        return SpecialEventService().createEvent(
            nameRu = "Будущий остров",
            nameEn = "Future Island",
            start = now.plusSeconds(7_200),
            end = now.plusSeconds(10_800),
            imagePath = "future-island.webp",
            castZone = CastZoneDTO(
                points = listOf(
                    CastZonePointDTO(0.12, 0.42),
                    CastZonePointDTO(0.88, 0.42),
                    CastZonePointDTO(0.88, 0.78),
                    CastZonePointDTO(0.12, 0.78),
                ),
            ),
            fish = listOf(SpecialEventFishSpec(fishId, 1.0)),
            weightPrizes = SpecialEventPrizeConfig(0, "[]"),
            countPrizes = SpecialEventPrizeConfig(0, "[]"),
            fishPrizes = SpecialEventPrizeConfig(0, "[]"),
        )
    }

    private data class ClubQuestScenario(
        val fishName: String,
        val rarity: String,
        val locationName: String,
        val weight: Double,
    )

    private fun clubQuestScenario(code: String): ClubQuestScenario = when (code) {
        "club_epic_20" -> ClubQuestScenario("Паку бурый", "epic", "Русло Амазонки", 12.0)
        "club_common_200" -> ClubQuestScenario("Уклейка", "common", "Пруд", 0.2)
        "club_uncommon_100" -> ClubQuestScenario("Пелядь", "uncommon", "Пруд", 1.1)
        "club_ruffe_40" -> ClubQuestScenario("Ёрш", "common", "Пруд", 0.2)
        "club_bream_30" -> ClubQuestScenario("Лещ", "uncommon", "Пруд", 1.2)
        "club_crucian_50" -> ClubQuestScenario("Карась", "common", "Пруд", 0.4)
        "club_roach_50" -> ClubQuestScenario("Плотва", "common", "Пруд", 0.25)
        "club_rare_50" -> ClubQuestScenario("Карп", "rare", "Пруд", 2.6)
        "club_perch_50" -> ClubQuestScenario("Окунь", "common", "Пруд", 0.3)
        "club_herring_50" -> ClubQuestScenario("Сельдь", "common", "Прибрежье моря", 0.4)
        else -> error("Unexpected quest code: $code")
    }

    private fun recordClubCatch(
        clubQuests: ClubQuestService,
        userId: Long,
        scenario: ClubQuestScenario,
        at: Instant,
    ) {
        val (fishId, locationId) = transaction {
            val fishId = Fish.select { Fish.name eq scenario.fishName }.single()[Fish.id].value
            val locationId = Locations.select { Locations.name eq scenario.locationName }.single()[Locations.id].value
            fishId to locationId
        }
        transaction {
            Catches.insert {
                it[Catches.userId] = userId
                it[Catches.fishId] = fishId
                it[Catches.weight] = scenario.weight
                it[Catches.locationId] = locationId
                it[Catches.createdAt] = at
                it[Catches.coins] = null
            }
        }
        clubQuests.updateOnCatch(userId, scenario.fishName, scenario.rarity, at)
    }

    private fun currentClubWeekInstant(dayOffset: Long = 0, secondOffset: Long = 0): Instant {
        val zone = ZoneId.of("Europe/Belgrade")
        val weekStart = LocalDate.now(zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return weekStart
            .plusDays(dayOffset)
            .atTime(12, 0)
            .atZone(zone)
            .toInstant()
            .plusSeconds(secondOffset)
    }

    private fun verifiedPurchase(
        productId: String,
        accountId: String,
        orderId: String,
    ): VerifiedPlayPurchase = VerifiedPlayPurchase(
        lineItems = listOf(
            VerifiedPlayLineItem(
                productId = productId,
                quantity = 1,
                acknowledgementState = "ACKNOWLEDGEMENT_STATE_PENDING",
                consumptionState = "CONSUMPTION_STATE_YET_TO_BE_CONSUMED",
            )
        ),
        orderId = orderId,
        obfuscatedAccountId = accountId,
        purchaseCompletionTime = Instant.parse("2026-04-09T10:15:30Z"),
        isTestPurchase = true,
    )

    private class FakePlayPurchaseVerifier(
        private val purchased: Map<String, VerifiedPlayPurchase> = emptyMap(),
        private val pending: Set<String> = emptySet(),
        private val cancelled: Set<String> = emptySet(),
    ) : PlayPurchaseVerifier {
        override suspend fun verifyPurchase(purchaseToken: String): PlayPurchaseVerificationResult {
            purchased[purchaseToken]?.let { return PlayPurchaseVerificationResult.Purchased(it) }
            if (purchaseToken in pending) return PlayPurchaseVerificationResult.Pending
            if (purchaseToken in cancelled) return PlayPurchaseVerificationResult.Cancelled
            return PlayPurchaseVerificationResult.NotFound
        }
    }
}
