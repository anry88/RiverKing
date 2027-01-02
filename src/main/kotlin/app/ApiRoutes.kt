package app

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.*
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.*
import org.slf4j.LoggerFactory
import service.CraftingService
import service.DurableFishingService
import service.FishingService
import service.KeepnetService
import service.LocationDTO
import service.RecentDTO
import service.RodDTO
import service.FishingService.LureDTO
import service.FishingService.CatchDTO
import service.TournamentService
import service.PrizeService
import service.RatingPrizeService
import service.I18n
import service.PrizeSpec
import service.COIN_PRIZE_ID
import service.ReferralService
import service.AchievementService
import service.QuestService
import service.ClubService
import service.ClubQuestService
import service.PrizeSource
import service.PlayPurchaseService
import service.PlayPurchaseVerifier
import service.GooglePlayPurchaseVerifier
import service.AccountDeletionService
import service.AndroidUpdateService
import service.CastZoneDTO
import db.AuthIdentities
import db.DbExecution
import db.Users
import service.PayService
import service.StarsPaymentService
import service.SpecialEvent
import service.SpecialEventClubEntry
import service.SpecialEventClubMemberEntry
import service.SpecialEventClubMemberLeaderboard
import service.SpecialEventLeaderboard
import service.SpecialEventPersonalEntry
import service.SpecialEventService
import util.FishingNetworkMetrics
import util.Metrics
import java.io.File
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** How the current request authenticated. Derived server-side, never from client input. */
enum class AuthChannel { TELEGRAM_MINI_APP, BROWSER, BEARER, DEV }

data class AuthContext(val userId: Long, val channel: AuthChannel)

private val versionedStartupArt = Regex("""web-startup/[^/]+/[^/]+-[0-9a-f]{12}\.webp""")
private val versionedContentArt = Regex("""web-content/[0-9a-f]{12}/(?:thumb|full)/[^/]+/[^/]+\.webp""")

/** Strong ETag for a per-user JSON board; changes whenever the payload changes. */
private fun boardEtag(json: String): String =
    "\"" + MessageDigest.getInstance("SHA-256").digest(json.toByteArray())
        .joinToString("") { "%02x".format(it) } + "\""

private fun ApplicationCall.ifNoneMatch(etag: String): Boolean =
    request.headers.getAll(HttpHeaders.IfNoneMatch).orEmpty()
        .flatMap { it.split(',') }
        .any { it.trim().let { value -> value == "*" || value.removePrefix("W/") == etag } }

/**
 * Dynamic boards are per-user and change with catches, so they may be stored
 * privately and revalidated: an unchanged board returns 304 instead of its body.
 */
private suspend inline fun <reified T : Any> ApplicationCall.respondBoardWithEtag(value: T) {
    val etag = boardEtag(Json.encodeToString(value))
    response.header(HttpHeaders.CacheControl, "private, no-cache")
    response.header(HttpHeaders.ETag, etag)
    if (ifNoneMatch(etag)) {
        respond(HttpStatusCode.NotModified)
        return
    }
    respond(value)
}


@Serializable
data class DailyRewardItemDTO(val name: String, val qty: Int)

@Serializable
data class MeCapabilitiesDTO(
    val play: Boolean,
    val clubs: Boolean,
    val tournaments: Boolean,
    val events: Boolean,
    val quests: Boolean,
    val achievements: Boolean,
    val referrals: Boolean,
    val linkTelegram: Boolean,
    val telegramNotifications: Boolean,
    val shareCatchToTelegram: Boolean,
    /** Payment methods the server accepts for the credential that authenticated this request. */
    val shop: List<String>,
    val recoverFishing: Boolean = false,
    val serverBites: Boolean = false,
    val clubCreateMinKg: Double = ClubService.MIN_CREATE_WEIGHT_KG,
)

@Serializable
data class MeResp(
    val id: Long,
    val username: String?,
    val needsNickname: Boolean,
    val lures: List<LureDTO>,
    val currentLureId: Long?,
    val rods: List<RodDTO>,
    val currentRodId: Long?,
    val totalWeight: Double,
    val todayWeight: Double,
    val locationId: Long,
    val locations: List<LocationDTO>,
    val caughtFishIds: List<Long>,
    val recent: List<RecentDTO>,
    val dailyAvailable: Boolean,
    val dailyStreak: Int,
    val dailyRewards: List<List<DailyRewardItemDTO>>,
    val autoFish: Boolean,
    val language: String,
    val coins: Long,
    val todayCoins: Long,
    val telegramLinked: Boolean,
    val telegramUsername: String? = null,
    val authProviders: List<String> = emptyList(),
    val capabilities: MeCapabilitiesDTO,
    val activeFishingCastId: String? = null,
)

fun Application.apiRoutes(
    env: Env,
    playPurchaseVerifier: PlayPurchaseVerifier? = null,
    botCasts: service.BotCastService = service.BotCastService(),
    clock: Clock = Clock.systemUTC(),
) {
    val fishing = FishingService(clock)
    val durableFishing = DurableFishingService(fishing)
    val crafting = CraftingService(clock)
    val auth = AuthService(env, fishing)
    val browserSessions = BrowserSessionService(env)
    val telegramLinks = TelegramLinkService(env, fishing, auth)
    val log = LoggerFactory.getLogger("Api")
    val stars = StarsPaymentService(env, fishing)
    val playPurchases = PlayPurchaseService(
        fishing = fishing,
        verifier = playPurchaseVerifier ?: GooglePlayPurchaseVerifier.fromEnv(env),
    )
    val tournaments = TournamentService()
    val ratingPrizes = RatingPrizeService()
    val clubs = ClubService()
    val clubQuests = ClubQuestService()
    val events = SpecialEventService(clock)
    val prizeService = PrizeService(tournaments, ratingPrizes, clubs, events)
    val bot = TelegramBot(env.botToken)
    val accountDeletion = AccountDeletionService(clubs)
    val rarityGroups = setOf("common", "uncommon", "rare", "epic", "mythic", "legendary")
    val androidUpdates = AndroidUpdateService(env)
    val mobileVersionGuardPrefixes = listOf(
        "/api/auth/password/",
        "/api/auth/google",
        "/api/auth/refresh",
        "/api/auth/logout",
        "/api/auth/telegram/mobile/",
        "/api/auth/telegram/link/",
    )

    suspend fun <T> onDb(block: () -> T): T = DbExecution.blocking(block)
    suspend fun <T> onDbTransaction(block: () -> T): T = DbExecution.transaction(block)

    fun ApplicationCall.isAndroidOrMobileApiCall(path: String): Boolean {
        val explicitAndroid = request.headers[AndroidUpdateService.HEADER_PLATFORM]
            ?.equals(AndroidUpdateService.PLATFORM_ANDROID, ignoreCase = true) == true
        val bearerAuth = request.headers[HttpHeaders.Authorization]
            ?.startsWith("Bearer ", ignoreCase = true) == true
        // Browser sessions reach the shared Telegram-link flow with an rksid
        // cookie instead of Android version headers. The flow is identical on
        // both surfaces, so a browser session must not be treated as a legacy
        // Android build.
        val browserTelegramLink = path.startsWith("/api/auth/telegram/link/") &&
            browserCookieToken(env) != null
        val mobileAuthFlow = mobileVersionGuardPrefixes.any { path.startsWith(it) } && !browserTelegramLink
        return explicitAndroid || bearerAuth || mobileAuthFlow
    }

    fun ApplicationCall.bearerToken(): String? {
        val header = request.headers[HttpHeaders.Authorization] ?: return null
        if (!header.startsWith("Bearer ", ignoreCase = true)) return null
        return header.removePrefix("Bearer ").trim().takeIf { it.isNotBlank() }
    }

    val testerBearer = AttributeKey<Long>("closed-test-player")

    // Log only a method and a path label; never read request bodies, headers or query values for telemetry.
    intercept(ApplicationCallPipeline.Plugins) {
        val path = call.request.path()
        // Admin routes use their own bearer token, never the tester's Telegram session.
        val adminPath = path.startsWith("/api/admin/")
        if (env.baitTesterIds != null && path.startsWith("/api/") && path != "/api/auth/telegram" &&
            !(adminPath && env.adminApiToken.isNotBlank())) {
            val paidShop = call.request.httpMethod == HttpMethod.Post &&
                path.startsWith("/api/shop/") && !path.endsWith("/coins")
            if (path.startsWith("/api/auth/") || path == "/api/create-invoice" || paidShop || adminPath) {
                call.respond(HttpStatusCode.Forbidden)
                finish()
                return@intercept
            }
            if (call.sessions.get<AppSession>() == null) {
                val token = call.bearerToken()
                val uid = token?.let { onDb { auth.resolveAccessToken(it) } }
                if (uid == null) {
                    call.respond(if (token == null || token == env.adminApiToken) HttpStatusCode.Forbidden else HttpStatusCode.Unauthorized)
                    finish()
                    return@intercept
                }
                call.attributes.put(testerBearer, uid)
            }
        }
        val telemetryPath = authSafeTelemetryPath(path)
        val method = call.request.httpMethod.value
        val trackRequest = path != "/metrics"
        val startedAtNanos = System.nanoTime()
        if (
            path.startsWith("/api/") &&
            path != "/api/mobile/update" &&
            call.isAndroidOrMobileApiCall(path)
        ) {
            // The internal floor is chosen by server route, not by client-controlled headers.
            val internalApi = adminPath || path == "/api/bot/cast"
            val update = androidUpdates.checkFromHeaders(call.request.headers, internalApi = internalApi)
            if (update.mandatory) {
                call.respond(HttpStatusCode.UpgradeRequired, update)
                if (trackRequest) {
                    Metrics.counter("api_call_total", mapOf("path" to telemetryPath, "method" to method))
                    Metrics.counter(
                        "api_call_status_total",
                        mapOf("path" to telemetryPath, "method" to method, "status" to HttpStatusCode.UpgradeRequired.value.toString()),
                    )
                }
                finish()
                return@intercept
            }
        }
        if (trackRequest) {
            log.info("call {} {}", method, telemetryPath)
            Metrics.counter(
                "api_call_total",
                mapOf(
                    "path" to telemetryPath,
                    "method" to method
                )
            )
        }
        try {
            proceed()
        } finally {
            if (trackRequest) {
                val durationMs = (System.nanoTime() - startedAtNanos) / 1_000_000.0
                val tags = mapOf("path" to telemetryPath, "method" to method)
                Metrics.counter("api_call_duration_ms_count", tags)
                Metrics.counter("api_call_duration_ms_sum", tags, durationMs)
                Metrics.gauge("api_call_duration_ms_last", durationMs, tags)
                call.response.status()?.let { status ->
                    Metrics.counter(
                        "api_call_status_total",
                        tags + ("status" to status.value.toString()),
                    )
                }
                log.info(
                    "done {} {} status={} durationMs={}",
                    method,
                    telemetryPath,
                    call.response.status()?.value ?: 0,
                    "%.1f".format(java.util.Locale.US, durationMs),
                )
            }
        }
    }

    // Browser sessions: reject state-changing calls without matching Origin/CSRF
    // before they can reach any game route.
    installBrowserMutationGuard(env, browserSessions)

    @Serializable
    data class CastReq(val wait: Int, val reaction: Double, val success: Boolean)

    @Serializable
    data class DurableStartReq(val operationId: String, val issuedAtMs: Long, val artHint: Boolean = false)

    @Serializable
    data class HookReq(val wait: Int, val reaction: Double)

    @Serializable
    data class ShopPackageItemDTO(
        val name: String,
        val qty: Int,
    )

    @Serializable
    data class ShopPackageDTO(
        val id: String,
        val name: String,
        val desc: String,
        val price: Int,
        val until: String? = null,
        val originalPrice: Int? = null,
        val discountStart: String? = null,
        val discountEnd: String? = null,
        val coinPrice: Int? = null,
        val rodCode: String? = null,
        val items: List<ShopPackageItemDTO> = emptyList(),
        /** True when the server built a browser catalog: coins are the only payment method. */
        val coinOnly: Boolean = false,
    )

    @Serializable
    data class ShopCategoryDTO(val id: String, val name: String, val packs: List<ShopPackageDTO>)

    @Serializable
    data class ShopBuyResp(val lures: List<LureDTO>, val currentLureId: Long?)

    @Serializable
    data class CoinPurchaseError(
        val error: String,
        val balance: Long? = null,
        val required: Int? = null,
    )

    @Serializable
    data class PaymentReq(
        val telegramChargeId: String,
        val providerChargeId: String? = null,
        val amount: Int = 0,
        val currency: String = "XTR",
    )

    @Serializable
    data class PlayPurchaseReq(
        val purchaseToken: String,
        val orderId: String? = null,
        val purchaseTimeMillis: Long? = null,
    )

    @Serializable
    data class InvoiceReq(val productId: String, val initData: String)

    @Serializable
    data class InvoiceResp(val invoice_url: String)

    @Serializable
    data class PrizeDTO(
        val id: Long,
        val packageId: String,
        val qty: Int,
        val rank: Int,
        val coins: Int? = null,
        val source: String = PrizeSource.TOURNAMENT.name.lowercase(),
        val sourceLabel: String? = null,
        val displayName: String? = null,
    )

    @Serializable
    data class PrizeSpecDTO(val packageId: String, val qty: Int, val coins: Int? = null, val displayName: String? = null)

    @Serializable
    data class AchievementPrizeDTO(val pack: String, val qty: Int, val coins: Int?, val displayName: String?)

    @Serializable
    data class AchievementClaimDTO(val code: String, val rewards: List<AchievementPrizeDTO>)

    @Serializable
    data class ReferralRewardDTO(val packageId: String, val qty: Int, val name: String)

    @Serializable
    data class ClubMemberDTO(
        val userId: Long,
        val name: String?,
        val role: String,
        val coins: Int,
    )

    @Serializable
    data class ClubWeekDTO(
        val weekStart: String,
        val totalCoins: Int,
        val members: List<ClubMemberDTO>,
    )

    @Serializable
    data class ClubQuestMemberDTO(
        val userId: Long,
        val name: String?,
        val role: String,
        val progress: Int,
    )

    @Serializable
    data class ClubQuestDTO(
        val code: String,
        val name: String,
        val description: String,
        val progress: Int,
        val target: Int,
        val rewardCoins: Int,
        val completed: Boolean,
        val members: List<ClubQuestMemberDTO>,
    )

    @Serializable
    data class ClubQuestWeekDTO(
        val weekStart: String,
        val quests: List<ClubQuestDTO>,
    )

    @Serializable
    data class ClubDetailsDTO(
        val id: Long,
        val name: String,
        val role: String,
        val memberCount: Int,
        val capacity: Int,
        val info: String,
        val minJoinWeightKg: Double,
        val recruitingOpen: Boolean,
        val currentWeek: ClubWeekDTO,
        val previousWeek: ClubWeekDTO,
        val currentQuestWeek: ClubQuestWeekDTO,
        val previousQuestWeek: ClubQuestWeekDTO,
    )

    @Serializable
    data class ClubChatMessageDTO(
        val id: Long,
        val message: String,
        val createdAt: String,
    )

    @Serializable
    data class ClubChatSendReq(
        val text: String = "",
    )

    @Serializable
    data class ClubSummaryDTO(
        val id: Long,
        val name: String,
        val memberCount: Int,
        val capacity: Int,
        val info: String,
        val minJoinWeightKg: Double,
        val recruitingOpen: Boolean,
    )

    fun ClubService.ClubWeekView.toDto(): ClubWeekDTO = ClubWeekDTO(
        weekStart = weekStart.toString(),
        totalCoins = totalCoins,
        members = members.map {
            ClubMemberDTO(
                userId = it.userId,
                name = it.name,
                role = it.role,
                coins = it.coins,
            )
        },
    )

    fun ClubService.ClubQuestWeekView.toDto(): ClubQuestWeekDTO = ClubQuestWeekDTO(
        weekStart = weekStart.toString(),
        quests = quests.map { quest ->
            ClubQuestDTO(
                code = quest.code,
                name = quest.name,
                description = quest.description,
                progress = quest.progress,
                target = quest.target,
                rewardCoins = quest.rewardCoins,
                completed = quest.completed,
                members = quest.members.map { member ->
                    ClubQuestMemberDTO(
                        userId = member.userId,
                        name = member.name,
                        role = member.role,
                        progress = member.progress,
                    )
                },
            )
        },
    )

    fun ClubService.ClubDetails.toDto(): ClubDetailsDTO = ClubDetailsDTO(
        id = id,
        name = name,
        role = role,
        memberCount = memberCount,
        capacity = capacity,
        info = info,
        minJoinWeightKg = minJoinWeightKg,
        recruitingOpen = recruitingOpen,
        currentWeek = currentWeek.toDto(),
        previousWeek = previousWeek.toDto(),
        currentQuestWeek = currentQuestWeek.toDto(),
        previousQuestWeek = previousQuestWeek.toDto(),
    )

    fun ClubService.ClubChatMessage.toDto(): ClubChatMessageDTO = ClubChatMessageDTO(
        id = id,
        message = message,
        createdAt = createdAt.toString(),
    )

    @Serializable
    data class TournamentDTO(
        val id: Long,
        val name: String,
        val startTime: Long,
        val endTime: Long,
        val fish: String? = null,
        val fishRarity: String? = null,
        val location: String? = null,
        val metric: String,
        val prizePlaces: Int,
    )

    @Serializable
    data class LeaderboardEntryDTO(
        val rank: Int,
        val userId: Long? = null,
        val user: String? = null,
        val value: Double,
        val catchId: Long? = null,
        val fish: String? = null,
        val fishId: Long? = null,
        val location: String? = null,
        val at: Long? = null,
        val prize: PrizeSpecDTO? = null,
    )

    fun packName(id: String, language: String) = fishing.findPack(id)?.let { I18n.text(it.name, language) }

    fun PrizeSpec.toDtoOrNull(language: String): PrizeSpecDTO? {
        val isCoins = pack == COIN_PRIZE_ID || coins != null
        return when {
            isCoins -> {
                val amount = coins ?: qty
                if (amount <= 0) null else PrizeSpecDTO(COIN_PRIZE_ID, amount, amount)
            }
            pack.isBlank() -> null
            else -> PrizeSpecDTO(pack, qty, coins, packName(pack, language))
        }
    }

    @Serializable
    data class CurrentTournamentDTO(
        val tournament: TournamentDTO,
        val leaderboard: List<LeaderboardEntryDTO>,
        val mine: LeaderboardEntryDTO? = null,
    )

    @Serializable
    data class SpecialEventDTO(
        val id: Long,
        val name: String,
        val startTime: Long,
        val endTime: Long,
        val imageUrl: String? = null,
        val castZone: CastZoneDTO? = null,
    )

    @Serializable
    data class SpecialEventClubEntryDTO(
        val rank: Int,
        val clubId: Long,
        val club: String,
        val value: Double,
        val prize: PrizeSpecDTO? = null,
    )

    @Serializable
    data class SpecialEventPersonalEntryDTO(
        val rank: Int,
        val userId: Long,
        val user: String? = null,
        val value: Double,
        val catchId: Long? = null,
        val fish: String,
        val fishId: Long,
        val rarity: String,
        val weight: Double,
        val at: Long,
        val prize: PrizeSpecDTO? = null,
    )

    @Serializable
    data class SpecialEventClubMemberEntryDTO(
        val rank: Int,
        val userId: Long,
        val user: String? = null,
        val role: String,
        val value: Double,
        val catchId: Long? = null,
        val fish: String? = null,
        val fishId: Long? = null,
        val rarity: String? = null,
        val weight: Double? = null,
        val at: Long? = null,
    )

    @Serializable
    data class SpecialEventClubMemberLeaderboardsDTO(
        val totalWeight: List<SpecialEventClubMemberEntryDTO>,
        val totalCount: List<SpecialEventClubMemberEntryDTO>,
        val topFish: List<SpecialEventClubMemberEntryDTO>,
    )

    @Serializable
    data class SpecialEventLeaderboardsDTO(
        val totalWeight: List<SpecialEventClubEntryDTO>,
        val totalCount: List<SpecialEventClubEntryDTO>,
        val personalFish: List<SpecialEventPersonalEntryDTO>,
        val mineTotalWeight: SpecialEventClubEntryDTO? = null,
        val mineTotalCount: SpecialEventClubEntryDTO? = null,
        val minePersonalFish: SpecialEventPersonalEntryDTO? = null,
    )

    @Serializable
    data class SpecialEventResponseDTO(
        val event: SpecialEventDTO,
        val leaderboards: SpecialEventLeaderboardsDTO,
        val clubMembers: SpecialEventClubMemberLeaderboardsDTO? = null,
    )

    @Serializable
    data class AuthUserDTO(
        val id: Long,
        val username: String?,
        val needsNickname: Boolean,
        val language: String,
    )

    @Serializable
    data class AuthResponseDTO(
        val accessToken: String,
        val accessTokenExpiresAt: Long,
        val refreshToken: String,
        val user: AuthUserDTO,
    )

    @Serializable
    data class TelegramLinkStartDTO(
        val sessionToken: String,
        val telegramLink: String,
        val expiresAt: Long,
    )

    @Serializable
    data class TelegramMobileLoginStatusDTO(
        val status: String,
        val error: String? = null,
        val accessToken: String? = null,
        val accessTokenExpiresAt: Long? = null,
        val refreshToken: String? = null,
        val user: AuthUserDTO? = null,
    )

    @Serializable
    data class TelegramLinkStatusDTO(
        val status: String,
        val error: String? = null,
        val telegramLinked: Boolean = false,
        val telegramUsername: String? = null,
    )

    @Serializable
    data class GoogleAuthReq(val idToken: String, val ref: String? = null)

    @Serializable
    data class PasswordRegisterReq(
        val login: String,
        val password: String,
        val language: String? = null,
        val ref: String? = null,
    )

    @Serializable
    data class PasswordLoginReq(val login: String, val password: String)

    @Serializable
    data class RefreshReq(val refreshToken: String)

    fun ApplicationCall.deviceInfo(): String? =
        request.headers[HttpHeaders.UserAgent]?.takeIf { it.isNotBlank() }

    suspend fun currentUserSummary(userId: Long): AuthUserDTO {
        val (displayName, language) = onDb {
            fishing.displayName(userId) to fishing.userLanguage(userId)
        }
        return AuthUserDTO(
            id = userId,
            username = displayName,
            needsNickname = displayName == null,
            language = language,
        )
    }

    suspend fun buildAuthResponse(result: AuthService.AuthResult): AuthResponseDTO =
        AuthResponseDTO(
            accessToken = result.accessToken,
            accessTokenExpiresAt = result.accessTokenExpiresAt.epochSecond,
            refreshToken = result.refreshToken,
            user = currentUserSummary(result.userId),
        )

    fun eventAssetUrl(imagePath: String?): String? {
        val fileName = imagePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return null
        return "${env.publicBaseUrl.trimEnd('/')}/event-assets/$fileName"
    }

    val book = service.FishingBook(fishing, crafting, ::eventAssetUrl)

    fun eventAssetFile(imagePath: String?): File? {
        val fileName = imagePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return null
        val root = File(env.eventAssetsDir).canonicalFile
        val file = File(root, fileName).canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) return null
        return file.takeIf { it.isFile }
    }

    fun eventAssetResourcePath(imagePath: String?): String? {
        val fileName = imagePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return null
        return "webapp/assets/backgrounds/$fileName"
    }

    suspend fun localizedCatch(catch: CatchDTO, language: String): CatchDTO {
        val location = onDb { fishing.catchLocationPresentation(catch.id, catch.location, language) }
        return catch.copy(
            fish = I18n.fish(catch.fish, language),
            location = location.name,
            locationImageUrl = eventAssetUrl(location.imagePath),
        )
    }

    fun SpecialEvent.toDto(language: String): SpecialEventDTO =
        SpecialEventDTO(
            id = id,
            name = if (language == "en") nameEn else nameRu,
            startTime = startTime.epochSecond,
            endTime = endTime.epochSecond,
            imageUrl = eventAssetUrl(imagePath),
            castZone = castZone,
        )

    fun SpecialEventClubEntry.toDto(language: String): SpecialEventClubEntryDTO =
        SpecialEventClubEntryDTO(
            rank = rank,
            clubId = clubId,
            club = club,
            value = value,
            prize = prize?.toDtoOrNull(language),
        )

    fun SpecialEventPersonalEntry.toDto(language: String): SpecialEventPersonalEntryDTO =
        SpecialEventPersonalEntryDTO(
            rank = rank,
            userId = userId,
            user = user,
            value = value,
            catchId = catchId,
            fish = I18n.fish(fish, language),
            fishId = fishId,
            rarity = rarity,
            weight = weight,
            at = at.epochSecond,
            prize = prize?.toDtoOrNull(language),
        )

    fun SpecialEventClubMemberEntry.toDto(language: String): SpecialEventClubMemberEntryDTO =
        SpecialEventClubMemberEntryDTO(
            rank = rank,
            userId = userId,
            user = user,
            role = role,
            value = value,
            catchId = catchId,
            fish = fish?.let { I18n.fish(it, language) },
            fishId = fishId,
            rarity = rarity,
            weight = weight,
            at = at?.epochSecond,
        )

    fun SpecialEventClubMemberLeaderboard.toDto(language: String): SpecialEventClubMemberLeaderboardsDTO =
        SpecialEventClubMemberLeaderboardsDTO(
            totalWeight = totalWeight.map { it.toDto(language) },
            totalCount = totalCount.map { it.toDto(language) },
            topFish = topFish.map { it.toDto(language) },
        )

    fun SpecialEventLeaderboard.toDto(language: String): SpecialEventResponseDTO =
        SpecialEventResponseDTO(
            event = event.toDto(language),
            leaderboards = SpecialEventLeaderboardsDTO(
                totalWeight = weight.map { it.toDto(language) },
                totalCount = count.map { it.toDto(language) },
                personalFish = fish.map { it.toDto(language) },
                mineTotalWeight = mineWeight?.toDto(language),
                mineTotalCount = mineCount?.toDto(language),
                minePersonalFish = mineFish?.toDto(language),
            ),
            clubMembers = clubMembers?.toDto(language),
        )

    /**
     * Resolve the authenticated principal together with the credential the
     * server actually accepted. Routes that expose channel-specific behaviour
     * (shop payments) must switch on this value, never on client headers.
     */
    suspend fun ApplicationCall.authContext(): AuthContext? {
        val browserClient = request.headers[BROWSER_CLIENT_HEADER]
            ?.equals(BROWSER_CLIENT_VALUE, ignoreCase = true) == true
        // The website declares its channel explicitly. When it does, never fall
        // back to an AppSession cookie: a shared cookie jar (Telegram Web on
        // desktop) must not make the site act as a different profile.
        if (!browserClient) {
            sessions.get<AppSession>()?.userId?.let { uid ->
                env.baitTesterIds?.let { testers ->
                    val tgId = onDbTransaction { Users.select { Users.id eq uid }.singleOrNull()?.get(Users.tgId) }
                    if (tgId == null || tgId !in testers) return null
                }
                return AuthContext(onDb { fishing.touchAuthenticatedUserById(uid) }, AuthChannel.TELEGRAM_MINI_APP)
            }
        }
        if (env.baitTesterIds != null) {
            return attributes.getOrNull(testerBearer)?.let { AuthContext(it, AuthChannel.BEARER) }
        }
        resolveBrowserSession(env, browserSessions)?.let { resolved ->
            return AuthContext(onDb { fishing.touchAuthenticatedUserById(resolved.userId) }, AuthChannel.BROWSER)
        }
        bearerToken()?.let { token ->
            onDb { auth.resolveAccessToken(token) }?.let { return AuthContext(it, AuthChannel.BEARER) }
        }
        return if (env.devMode) {
            AuthContext(onDb { fishing.ensureUserByTgId(1L) }, AuthChannel.DEV)
        } else null
    }

    suspend fun ApplicationCall.requireUserId(): Long? = authContext()?.userId

    suspend fun readProfile(authContext: AuthContext): MeResp {
        val uid = authContext.userId
        onDb { fishing.resetStaleCasting(uid) }
        val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
        val lures = onDb { fishing.listLures(uid) }.map { it.localized(language) }
        val rods = onDb { fishing.listRods(uid) }.map { it.copy(name = I18n.rod(it.name, language)) }
        val totalWeight = onDb { fishing.totalCaughtKg(uid) }
        val todayWeight = onDb { fishing.todayCaughtKg(uid) }
        val locs = onDb { fishing.locations(uid, language, ::eventAssetUrl) }.map {
            if (it.isEvent) it else it.copy(name = I18n.location(it.name, language))
        }
        val dailyAvailable = onDb { fishing.canClaimDaily(uid) }
        val dailyStreak = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.dailyStreak] }

        val dailyRewards = onDb { fishing.dailyRewardSchedule(uid) }.map { day ->
            day.map { DailyRewardItemDTO(I18n.lure(it.name, language), it.qty) }
        }
        val displayName = onDb { fishing.displayName(uid) }
        val storedLoc = onDbTransaction {
            Users.selectAll().where { Users.id eq uid }.single()[Users.currentLocationId]?.value
        }
        val currentLocId = storedLoc?.takeIf { id -> locs.any { it.id == id && it.unlocked } }
            ?: locs.first { it.unlocked }.id

        if (storedLoc != currentLocId) {
            onDbTransaction {
                Users.update({ Users.id eq uid }) {
                    it[currentLocationId] = currentLocId
                }
            }
        }
        val (currentLureId, activeFishingCastId) = onDbTransaction {
            val userRow = Users.select { Users.id eq uid }.single()
            val activeCastId = userRow[Users.activeFishingCastId]
                ?.takeIf { id ->
                    userRow[Users.isCasting] && (authContext.channel != AuthChannel.BEARER || env.baitFishingEnabled) &&
                        (!env.baitFishingEnabled || db.DurableFishingCasts.selectAll().where {
                            db.DurableFishingCasts.castId eq id
                        }.any())
                }
            userRow[Users.currentLureId]?.value to activeCastId?.toString()
        }
        val currentRodId = onDbTransaction {
            Users.select { Users.id eq uid }.single()[Users.currentRodId]?.value
        }
        val recent = onDb { fishing.recent(uid) }.map { r ->
            r.copy(
                fish = I18n.fish(r.fish, language),
                location = onDb { fishing.localizedLocationName(r.location, language) }
            )
        }
        val caughtFishIds = onDb { fishing.caughtFishIds(uid) }
        val autoFish = onDbTransaction {
            Users.select { Users.id eq uid }.single()[Users.autoFishUntil]
                ?.isAfter(Instant.now()) ?: false
        }
        val telegramLinked = onDbTransaction {
            Users.select { Users.id eq uid }.single()[Users.tgId] != null
        }
        val telegramUsername = onDbTransaction {
            Users.select { Users.id eq uid }.single()[Users.username]
                ?.takeIf { telegramLinked && it.isNotBlank() }
        }
        val authProviders = onDbTransaction {
            AuthIdentities
                .slice(AuthIdentities.provider)
                .select { AuthIdentities.userId eq uid }
                .map { it[AuthIdentities.provider] }
                .distinct()
        }
        val totalCoins = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.coins] }
        val todayCoins = onDb { fishing.todayCoins(uid) }

        val paymentMethods = buildList {
            add("coins")
            if (env.baitTesterIds != null) return@buildList
            if (authContext.channel == AuthChannel.TELEGRAM_MINI_APP || authContext.channel == AuthChannel.DEV) {
                add("telegram_stars")
            }
            if (authContext.channel == AuthChannel.BEARER || authContext.channel == AuthChannel.DEV) {
                add("play")
            }
        }
        val capabilities = MeCapabilitiesDTO(
            play = true,
            clubs = true,
            tournaments = true,
            events = true,
            quests = true,
            achievements = true,
            referrals = true,
            linkTelegram = !telegramLinked,
            telegramNotifications = telegramLinked,
            shareCatchToTelegram = telegramLinked,
            shop = paymentMethods,
            recoverFishing = authContext.channel == AuthChannel.BEARER,
            serverBites = env.baitFishingEnabled,
            clubCreateMinKg = ClubService.minCreateWeightKg,
        )

        return MeResp(
            uid,
            displayName,
            displayName == null,
            lures,
            currentLureId,
            rods,
            currentRodId,
            totalWeight,
            todayWeight,
            currentLocId,
            locs,
            caughtFishIds,
            recent,
            dailyAvailable,
            dailyStreak,
            dailyRewards,
            autoFish,
            language,
            totalCoins,
            todayCoins,
            telegramLinked,
            telegramUsername,
            authProviders,
            capabilities,
            activeFishingCastId,
        )
    }

    // An optional bootstrap profile can fail independently of successful session creation.
    suspend fun tryStartupProfile(context: AuthContext): MeResp? = try {
        readProfile(context)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        log.warn("Could not include optional startup profile")
        null
    }

    suspend fun fishingLanguage(userId: Long): String =
        onDbTransaction { Users.select { Users.id eq userId }.single()[Users.language] }

    fun localizedDurableHook(result: FishingService.HookResultDTO, language: String) = result.copy(
        hookedFish = result.hookedFish?.let {
            it.copy(fish = I18n.fish(it.fish, language), location = I18n.location(it.location, language))
        }
    )

    suspend fun localizedDurableResult(result: FishingService.CastResultDTO, language: String) = result.copy(
        catch = result.catch?.let { localizedCatch(it, language) },
        unlockedLocations = result.unlockedLocations.map { I18n.location(it, language) },
        unlockedRods = result.unlockedRods.map { I18n.rod(it, language) },
        questUpdates = QuestService.localizeUpdates(result.questUpdates, language),
    )

    fun parseFishingId(raw: String?): UUID {
        if (raw?.length != 36) throw IllegalArgumentException("invalid fishing id")
        return UUID.fromString(raw).also { require(it.toString().equals(raw, ignoreCase = true)) }
    }

    suspend fun ApplicationCall.durableFishingCall(action: suspend (Long) -> Unit) {
        response.header(HttpHeaders.CacheControl, "no-store")
        val userId = requireUserId() ?: return respond(HttpStatusCode.Unauthorized)
        try {
            action(userId)
        } catch (e: DurableFishingService.Conflict) {
            e.retryAfterSeconds?.let { response.header(HttpHeaders.RetryAfter, it.toString()) }
            respond(HttpStatusCode.Conflict, mapOf("error" to e.code))
        } catch (_: DurableFishingService.Missing) {
            respond(HttpStatusCode.NotFound)
        } catch (e: SpecialEventService.SpecialEventException) {
            respond(HttpStatusCode.BadRequest, mapOf("error" to e.code))
        } catch (_: IllegalArgumentException) {
            respond(HttpStatusCode.BadRequest, mapOf("error" to "cast_rejected"))
        }
    }

    @Serializable
    data class CraftError(val error: String, val message: String, val quote: CraftingService.Quote? = null)

    suspend fun ApplicationCall.craftingCall(action: suspend (Long) -> Unit) {
        response.header(HttpHeaders.CacheControl, "no-store")
        val uid = requireUserId() ?: return respond(HttpStatusCode.Unauthorized)
        if (!env.baitFishingEnabled) return respond(HttpStatusCode.NotFound)
        try {
            action(uid)
        } catch (e: CraftingService.Rejected) {
            val en = fishingLanguage(uid) == "en"
            val status = when (e.code) {
                "invalid_request" -> HttpStatusCode.BadRequest
                "recipe_not_found" -> HttpStatusCode.NotFound
                else -> HttpStatusCode.Conflict
            }
            val message = when (e.code) {
                "recipe_changed" -> if (en) "Refresh the recipes." else "Обновите список рецептов."
                "recipe_not_found" -> if (en) "Recipe not found." else "Рецепт не найден."
                "operation_conflict" -> if (en) "This operation ID is already in use." else "Этот ID операции уже использован."
                "insufficient_resources" -> if (en) "Not enough fish or coins." else "Не хватает рыбы или монет."
                "inventory_full" -> if (en) "Too many baits for this inventory." else "В инвентаре не хватит места."
                else -> if (en) "Invalid crafting request." else "Некорректный запрос на изготовление."
            }
            respond(status, CraftError(e.code, message, e.quote))
        }
    }

    suspend fun ApplicationCall.craftingRequest(): CraftingService.Request = try {
        receive<CraftingService.Request>()
    } catch (_: io.ktor.server.plugins.BadRequestException) {
        throw CraftingService.Rejected("invalid_request")
    } catch (_: ContentTransformationException) {
        throw CraftingService.Rejected("invalid_request")
    }

    suspend fun ApplicationCall.rotateSession() {
        val req = try { receive<RefreshReq>() } catch (_: Exception) {
            return respond(HttpStatusCode.BadRequest)
        }
        val result = try {
            onDb { auth.refresh(req.refreshToken, deviceInfo()) }
        } catch (e: AuthService.AuthException) {
            return respond(HttpStatusCode.Unauthorized, mapOf("error" to e.message))
        }
        respond(buildAuthResponse(result))
    }

    suspend fun ApplicationCall.endSession() {
        val req = try { receive<RefreshReq>() } catch (_: Exception) {
            return respond(HttpStatusCode.BadRequest)
        }
        onDb { auth.logout(req.refreshToken) }
        respond(HttpStatusCode.NoContent)
    }

    routing {
        get("/api/fishing/book") {
            call.craftingCall { uid ->
                val params = call.request.queryParameters
                val key = params["page"] ?: "baits"
                val count = (params["batches"] ?: "1").toIntOrNull() ?: throw CraftingService.Rejected("invalid_request")
                call.respond(onDb { book.page(uid, key, count) })
            }
        }
        route("/api/crafting") {
            get("/recipes") {
                call.craftingCall { uid -> call.respond(onDb { crafting.workshop(uid) }) }
            }
            post("/preview") {
                call.craftingCall { uid ->
                    val request = call.craftingRequest()
                    call.respond(onDb { crafting.preview(uid, request) })
                }
            }
            post("/execute") {
                call.craftingCall { uid ->
                    val request = call.craftingRequest()
                    call.respond(onDb { crafting.execute(uid, request) })
                }
            }
        }

        route("/api/fishing/v2") {
            post("/start") {
                call.durableFishingCall { uid ->
                    val request = call.receive<DurableStartReq>()
                    val operation = parseFishingId(request.operationId)
                    val result = onDb { durableFishing.start(uid, operation, request.issuedAtMs, request.artHint) }
                    call.respond(result)
                }
            }
            post("/{id}/hook") {
                call.durableFishingCall { uid ->
                    val id = parseFishingId(call.parameters["id"])
                    val request = call.receive<HookReq>()
                    val result = onDb { durableFishing.hook(uid, id, request.wait, request.reaction) }
                    call.respond(localizedDurableHook(result, fishingLanguage(uid)))
                }
            }
            post("/{id}/finish") {
                call.durableFishingCall { uid ->
                    val id = parseFishingId(call.parameters["id"])
                    val request = call.receive<CastReq>()
                    val result = onDb { durableFishing.finish(uid, id, request.wait, request.reaction, request.success) }
                    call.respond(localizedDurableResult(result, fishingLanguage(uid)))
                }
            }
            post("/{id}/abandon") {
                call.durableFishingCall { uid ->
                    val id = parseFishingId(call.parameters["id"])
                    onDb { fishing.abandonCast(uid, id) }
                    call.respond(HttpStatusCode.NoContent)
                }
            }
            get("/{id}") {
                call.durableFishingCall { uid ->
                    val id = parseFishingId(call.parameters["id"])
                    val result = onDb { durableFishing.state(uid, id) }
                    val language = fishingLanguage(uid)
                    call.respond(result.copy(
                        hook = result.hook?.let { localizedDurableHook(it, language) },
                        result = result.result?.let { localizedDurableResult(it, language) },
                    ))
                }
            }
        }

        get("/api/mobile/update") {
            val headers = call.request.headers
            call.respond(
                androidUpdates.check(
                    versionCode = call.request.queryParameters["versionCode"]?.toIntOrNull()
                        ?: headers[AndroidUpdateService.HEADER_VERSION_CODE]?.toIntOrNull(),
                    versionName = call.request.queryParameters["versionName"]
                        ?: headers[AndroidUpdateService.HEADER_VERSION_NAME],
                    channel = call.request.queryParameters["channel"]
                        ?: headers[AndroidUpdateService.HEADER_CHANNEL],
                    localeHint = call.request.queryParameters["lang"]
                        ?: headers[HttpHeaders.AcceptLanguage],
                )
            )
        }

        get("/event-assets/{file}") {
            val fileName = call.parameters["file"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
                return@get call.respond(HttpStatusCode.BadRequest)
            }
            val root = File(env.eventAssetsDir).canonicalFile
            val file = File(root, fileName).canonicalFile
            if (!file.path.startsWith(root.path + File.separator)) {
                return@get call.respond(HttpStatusCode.NotFound)
            }
            val bytes = withContext(Dispatchers.IO) {
                if (file.isFile) {
                    file.readBytes()
                } else {
                    call.application.environment.classLoader
                        .getResourceAsStream("webapp/assets/backgrounds/$fileName")
                        ?.use { it.readBytes() }
                }
            } ?: return@get call.respond(HttpStatusCode.NotFound)
            val contentType = ContentType.fromFilePath(fileName).firstOrNull()
                ?: ContentType.Application.OctetStream
            call.response.header(HttpHeaders.CacheControl, "public, max-age=86400")
            call.respondBytes(bytes, contentType)
        }

        get("/api/assets/{path...}") {
            call.response.header(HttpHeaders.Vary, "Cookie, Authorization")
            if (call.requireUserId() == null) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                return@get call.respond(HttpStatusCode.Unauthorized)
            }
            val segments = call.parameters.getAll("path")?.takeIf { it.isNotEmpty() }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            val sanitized = segments.map { it.trim() }
            if (sanitized.any { segment ->
                    segment.isEmpty() || segment == "." || segment == ".." ||
                        segment.contains("..") || segment.contains('\\')
                }) {
                return@get call.respond(HttpStatusCode.BadRequest)
            }
            val relativePath = sanitized.joinToString("/")
            val resourcePath = "webapp/assets/$relativePath"
            val resourceStream = call.application.environment.classLoader
                .getResourceAsStream(resourcePath)
                ?: return@get call.respond(HttpStatusCode.NotFound)
            val immutable = versionedStartupArt.matches(relativePath) || versionedContentArt.matches(relativePath)
            val (bytes, etag) = withContext(Dispatchers.IO) {
                val data = resourceStream.use { it.readBytes() }
                // Legacy names are stable while bytes can change after a release.
                val hash = if (immutable) null else MessageDigest.getInstance("SHA-256")
                    .digest(data).joinToString("") { "%02x".format(it) }
                data to hash?.let { "\"$it\"" }
            }
            val contentType = ContentType.fromFilePath(relativePath).firstOrNull()
                ?: ContentType.Application.OctetStream
            val policy = if (immutable) "private, max-age=31536000, immutable" else "private, no-cache"
            call.response.header(HttpHeaders.CacheControl, policy)
            if (etag != null) {
                call.response.header(HttpHeaders.ETag, etag)
                val revalidation = call.request.headers.getAll(HttpHeaders.IfNoneMatch).orEmpty()
                    .flatMap { it.split(',') }
                    .any { it.trim().let { value -> value == "*" || value.removePrefix("W/") == etag } }
                if (revalidation) return@get call.respond(HttpStatusCode.NotModified)
            }
            call.respondBytes(bytes, contentType)
        }

        // Telegram WebApp auth: client sends initData in a header
        post("/api/auth/telegram") {
            // The closed test exposes only this Telegram endpoint through its tunnel.
            val android = call.request.queryParameters["android"]
            if (env.baitTesterIds != null && android != null) {
                if (call.request.headers[AndroidUpdateService.HEADER_PLATFORM] != AndroidUpdateService.PLATFORM_ANDROID) {
                    return@post call.respond(HttpStatusCode.Forbidden)
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                return@post when (android) {
                    "session" -> call.rotateSession()
                    "logout" -> call.endSession()
                    else -> call.respond(HttpStatusCode.BadRequest)
                }
            }
            val initData = call.request.headers["Telegram-Init-Data"] ?: call.receiveText()
            if (initData.isBlank()) return@post call.respond(HttpStatusCode.BadRequest, "missing initData")
            val tgUser = try {
                TgWebAppAuth.verifyAndExtractUser(initData, env.botToken)
            } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.Unauthorized, "bad initData")
            }
            if (env.baitTesterIds != null && tgUser.id !in env.baitTesterIds) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val startParam = TgWebAppAuth.extractStartParam(initData)
            val ref = call.request.queryParameters["ref"] ?: startParam
            val userId = onDb {
                fishing.ensureUserByTgId(
                    tgUser.id,
                    tgUser.firstName,
                    tgUser.lastName,
                    tgUser.username,
                    tgUser.languageCode,
                    ref,
                    registrationSource = startParam ?: ref ?: "telegram",
                )
            }
            call.sessions.set(AppSession(userId))
            if (call.request.queryParameters["profile"] == "1") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                val profile = tryStartupProfile(AuthContext(userId, AuthChannel.TELEGRAM_MINI_APP))
                if (profile != null) call.respond(profile) else call.respond(HttpStatusCode.OK)
            } else {
                call.respond(HttpStatusCode.OK)
            }
        }

        post("/api/auth/telegram/mobile/start") {
            val started = onDb { telegramLinks.startMobileLogin() }
            call.respond(
                TelegramLinkStartDTO(
                    sessionToken = started.sessionToken,
                    telegramLink = started.telegramLink,
                    expiresAt = started.expiresAt.epochSecond,
                )
            )
        }

        get("/api/auth/telegram/mobile/status/{token}") {
            val token = call.parameters["token"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@get call.respond(HttpStatusCode.BadRequest)
            val status = onDb { telegramLinks.pollMobileLogin(token, deviceInfo = call.deviceInfo()) }
            val authResult = status.authResult
            call.respond(
                TelegramMobileLoginStatusDTO(
                    status = status.status,
                    error = status.error,
                    accessToken = authResult?.accessToken,
                    accessTokenExpiresAt = authResult?.accessTokenExpiresAt?.epochSecond,
                    refreshToken = authResult?.refreshToken,
                    user = authResult?.let { currentUserSummary(it.userId) },
                )
            )
        }

        post("/api/auth/telegram/link/start") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val started = onDb { telegramLinks.startTelegramLink(uid) }
            call.respond(
                TelegramLinkStartDTO(
                    sessionToken = started.sessionToken,
                    telegramLink = started.telegramLink,
                    expiresAt = started.expiresAt.epochSecond,
                )
            )
        }

        get("/api/auth/telegram/link/status/{token}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val token = call.parameters["token"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@get call.respond(HttpStatusCode.BadRequest)
            val status = onDb { telegramLinks.pollTelegramLink(uid, token) }
            call.respond(
                TelegramLinkStatusDTO(
                    status = status.status,
                    error = status.error,
                    telegramLinked = status.telegramLinked,
                    telegramUsername = status.telegramUsername,
                )
            )
        }

        post("/api/auth/google") {
            val req = try { call.receive<GoogleAuthReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                onDb {
                    auth.loginGoogle(
                        idToken = req.idToken,
                        refToken = req.ref,
                        deviceInfo = call.deviceInfo(),
                    )
                }
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to e.message))
            }
            call.respond(buildAuthResponse(result))
        }

        post("/api/auth/password/register") {
            val req = try { call.receive<PasswordRegisterReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                onDb {
                    auth.registerPassword(
                        login = req.login,
                        password = req.password,
                        language = req.language,
                        refToken = req.ref,
                        deviceInfo = call.deviceInfo(),
                    )
                }
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.message))
            }
            call.respond(buildAuthResponse(result))
        }

        post("/api/auth/password/login") {
            val req = try { call.receive<PasswordLoginReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                onDb { auth.loginPassword(req.login, req.password, call.deviceInfo()) }
            } catch (e: AuthService.TooManyAttemptsException) {
                call.response.header(HttpHeaders.RetryAfter, e.retryAfterSeconds.toString())
                return@post call.respond(
                    HttpStatusCode.TooManyRequests,
                    TooManyAttemptsError("too_many_attempts", e.retryAfterSeconds),
                )
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to e.message))
            }
            call.respond(buildAuthResponse(result))
        }

        post("/api/auth/refresh") { call.rotateSession() }
        post("/api/auth/logout") { call.endSession() }

        post("/api/account/delete") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            onDb { accountDeletion.deleteAccount(uid) }
            call.sessions.clear<AppSession>()
            if (call.browserCookieToken(env) != null) call.clearBrowserSessionCookie(env)
            call.respond(HttpStatusCode.NoContent)
        }

        get("/api/me") {
            val authContext = call.authContext() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(readProfile(authContext))
        }

        post("/api/nickname") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            @Serializable data class NickReq(val nickname: String)
            val req = call.receive<NickReq>()
            val sanitized = onDb { fishing.setNickname(uid, req.nickname) }
            call.respond(HttpStatusCode.OK, mapOf("nickname" to sanitized))
        }

        post("/api/language") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            @Serializable data class LangReq(val language: String)
            val req = call.receive<LangReq>()
            onDb { fishing.setLanguage(uid, req.language) }
            call.respond(HttpStatusCode.OK)
        }

        get("/api/tournament/current") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val t = onDb { tournaments.currentTournament() }
                ?: return@get call.respond(HttpStatusCode.NoContent)
            val (top, mine) = onDb { tournaments.leaderboard(t, uid, t.prizePlaces) }
            val prizes = try { Json.decodeFromString<List<PrizeSpec>>(t.prizesJson) } catch (_: Exception) { emptyList() }
            val fishRarity = t.fish?.let { f -> if (f in rarityGroups) f else onDb { fishing.fishRarity(f) } }
            val fishName = t.fish?.takeUnless { it in rarityGroups }?.let { I18n.fish(it, language) }
            val dto = TournamentDTO(
                id = t.id,
                name = if (language == "en") t.nameEn else t.nameRu,
                startTime = t.startTime.epochSecond,
                endTime = t.endTime.epochSecond,
                fish = fishName,
                fishRarity = fishRarity,
                location = t.location?.let { I18n.location(it, language) },
                metric = t.metric.lowercase(),
                prizePlaces = t.prizePlaces,
            )
            val resp = CurrentTournamentDTO(
                tournament = dto,
                leaderboard = top.map {
                    LeaderboardEntryDTO(
                        rank = it.rank,
                        userId = it.userId,
                        user = it.user,
                        value = it.value,
                        catchId = it.catchId,
                        fish = it.fish?.let { f -> I18n.fish(f, language) },
                        fishId = it.fishId,
                        location = it.location?.let { l -> I18n.location(l, language) },
                        at = it.at?.epochSecond,
                        prize = prizes.getOrNull(it.rank - 1)?.toDtoOrNull(language),
                    )
                },
                mine = mine?.let {
                    LeaderboardEntryDTO(
                        rank = it.rank,
                        userId = it.userId,
                        user = it.user,
                        value = it.value,
                        catchId = it.catchId,
                        fish = it.fish?.let { f -> I18n.fish(f, language) },
                        fishId = it.fishId,
                        location = it.location?.let { l -> I18n.location(l, language) },
                        at = it.at?.epochSecond,
                        prize = prizes.getOrNull(it.rank - 1)?.toDtoOrNull(language),
                    )
                },
            )
            call.respondBoardWithEtag(resp)
        }

        get("/api/events/current") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val event = onDb { events.currentEvent() } ?: return@get call.respond(HttpStatusCode.NoContent)
            val leaderboard = onDb { events.leaderboard(event.id, uid, limit = 20) }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondBoardWithEtag(leaderboard.toDto(language))
        }

        get("/api/events/previous") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val event = onDb { events.previousEvent() } ?: return@get call.respond(HttpStatusCode.NoContent)
            val leaderboard = onDb { events.leaderboard(event.id, uid, limit = 20) }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondBoardWithEtag(leaderboard.toDto(language))
        }

        get("/api/events/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            val leaderboard = onDb { events.leaderboard(id, uid, limit = 20) }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondBoardWithEtag(leaderboard.toDto(language))
        }

        get("/api/achievements") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val list = onDb { AchievementService.list(uid, language) }
            Metrics.counter("achievements_view_total", mapOf("source" to "app"))
            call.respond(list)
        }

        get("/api/quests") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val list = onDb { QuestService.list(uid, language, club = clubQuests.list(uid, language)) }
            Metrics.counter("quests_view_total", mapOf("source" to "app"))
            call.respond(list)
        }

        post("/api/achievements/{code}/claim") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val code = call.parameters["code"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val language = onDb { fishing.userLanguage(uid) }
            val reward = onDb { AchievementService.claim(uid, code) }
                ?: return@post call.respond(HttpStatusCode.NotFound)
            reward.rewards.forEach { prize ->
                when {
                    prize.pack.equals(COIN_PRIZE_ID, ignoreCase = true) -> {
                        val amount = prize.coins ?: prize.qty
                        onDb { fishing.addCoins(uid, amount) }
                    }
                    prize.pack.isNotBlank() -> {
                        repeat(prize.qty.coerceAtLeast(1)) { onDb { fishing.buyPackage(uid, prize.pack) } }
                    }
                }
            }
            Metrics.counter("achievements_claim_total", mapOf("source" to "app", "code" to code))
            call.respond(AchievementClaimDTO(reward.code, reward.rewards.map { prize ->
                AchievementPrizeDTO(prize.pack, prize.qty, prize.coins, packName(prize.pack, language))
            }))
        }

        get("/api/tournament/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            val t = onDb { tournaments.getTournament(id) } ?: return@get call.respond(HttpStatusCode.NotFound)
            val (top, mine) = onDb { tournaments.leaderboard(t, uid, t.prizePlaces) }
            val prizes = try { Json.decodeFromString<List<PrizeSpec>>(t.prizesJson) } catch (_: Exception) { emptyList() }
            val fishRarity = t.fish?.let { f -> if (f in rarityGroups) f else onDb { fishing.fishRarity(f) } }
            val fishName = t.fish?.takeUnless { it in rarityGroups }?.let { I18n.fish(it, language) }
            val dto = TournamentDTO(
                id = t.id,
                name = if (language == "en") t.nameEn else t.nameRu,
                startTime = t.startTime.epochSecond,
                endTime = t.endTime.epochSecond,
                fish = fishName,
                fishRarity = fishRarity,
                location = t.location?.let { I18n.location(it, language) },
                metric = t.metric.lowercase(),
                prizePlaces = t.prizePlaces,
            )
            val resp = CurrentTournamentDTO(
                tournament = dto,
                leaderboard = top.map {
                    LeaderboardEntryDTO(
                        rank = it.rank,
                        userId = it.userId,
                        user = it.user,
                        value = it.value,
                        catchId = it.catchId,
                        fish = it.fish?.let { f -> I18n.fish(f, language) },
                        fishId = it.fishId,
                        location = it.location?.let { l -> I18n.location(l, language) },
                        at = it.at?.epochSecond,
                        prize = prizes.getOrNull(it.rank - 1)?.toDtoOrNull(language),
                    )
                },
                mine = mine?.let {
                    LeaderboardEntryDTO(
                        rank = it.rank,
                        userId = it.userId,
                        user = it.user,
                        value = it.value,
                        catchId = it.catchId,
                        fish = it.fish?.let { f -> I18n.fish(f, language) },
                        fishId = it.fishId,
                        location = it.location?.let { l -> I18n.location(l, language) },
                        at = it.at?.epochSecond,
                        prize = prizes.getOrNull(it.rank - 1)?.toDtoOrNull(language),
                    )
                },
            )
            call.respondBoardWithEtag(resp)
        }

        get("/api/tournaments/upcoming") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val list = onDb { tournaments.upcomingTournaments() }.map { t ->
                val fishRarity = t.fish?.let { f -> if (f in rarityGroups) f else onDb { fishing.fishRarity(f) } }
                val fishName = t.fish?.takeUnless { it in rarityGroups }?.let { I18n.fish(it, language) }
                TournamentDTO(
                    id = t.id,
                    name = if (language == "en") t.nameEn else t.nameRu,
                    startTime = t.startTime.epochSecond,
                    endTime = t.endTime.epochSecond,
                    fish = fishName,
                    fishRarity = fishRarity,
                    location = t.location?.let { I18n.location(it, language) },
                    metric = t.metric.lowercase(),
                    prizePlaces = t.prizePlaces,
                )
            }
            call.respond(list)
        }

        get("/api/tournaments/past") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val list = onDb { tournaments.pastTournaments() }.map { t ->
                val fishRarity = t.fish?.let { f -> if (f in rarityGroups) f else onDb { fishing.fishRarity(f) } }
                val fishName = t.fish?.takeUnless { it in rarityGroups }?.let { I18n.fish(it, language) }
                TournamentDTO(
                    id = t.id,
                    name = if (language == "en") t.nameEn else t.nameRu,
                    startTime = t.startTime.epochSecond,
                    endTime = t.endTime.epochSecond,
                    fish = fishName,
                    fishRarity = fishRarity,
                    location = t.location?.let { I18n.location(it, language) },
                    metric = t.metric.lowercase(),
                    prizePlaces = t.prizePlaces,
                )
            }
            call.respond(list)
        }

        get("/api/prizes") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val pending = onDb { prizeService.pendingPrizes(uid, language) }.map {
                PrizeDTO(
                    it.id,
                    it.packageId,
                    it.qty,
                    it.rank,
                    it.coins,
                    it.source.name.lowercase(),
                    it.sourceLabel,
                    packName(it.packageId, language),
                )
            }
            call.respond(pending)
        }

        post("/api/prizes/{id}/claim") {
            val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val source = call.request.queryParameters["source"]?.let { name ->
                PrizeSource.entries.find { it.name.equals(name, ignoreCase = true) }
                    ?: return@post call.respond(HttpStatusCode.BadRequest)
            }
            val (lures, current) = try {
                onDb { prizeService.claimPrize(uid, id, fishing, source) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { return@post call.respond(HttpStatusCode.BadRequest) }
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val lures2 = lures.map { it.localized(language) }
            call.respond(ShopBuyResp(lures2, current))
        }

        get("/api/club") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val details = onDb { clubs.clubDetails(uid) } ?: return@get call.respond(HttpStatusCode.NoContent)
            call.respond(details.toDto())
        }

        get("/api/club/chat") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val beforeId = call.request.queryParameters["beforeId"]?.toLongOrNull()
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()
            val messages = try {
                onDb { clubs.clubChat(uid, beforeId, limit) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "not_in_club" -> HttpStatusCode.Conflict
                    else -> HttpStatusCode.BadRequest
                }
                return@get call.respond(status, mapOf("error" to e.code))
            }
            call.respond(messages.map { it.toDto() })
        }

        post("/api/club/chat") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val req = call.receive<ClubChatSendReq>()
            val message = try {
                onDb { clubs.sendChatMessage(uid, req.text) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "not_in_club" -> HttpStatusCode.Conflict
                    "message_empty" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(message.toDto())
        }

        get("/api/club/search") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val query = call.request.queryParameters["q"]
            val list = onDb { clubs.searchClubs(uid, query) }.map {
                ClubSummaryDTO(
                    it.id,
                    it.name,
                    it.memberCount,
                    it.capacity,
                    it.info,
                    it.minJoinWeightKg,
                    it.recruitingOpen,
                )
            }
            call.respond(list)
        }

        post("/api/club/create") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            @Serializable data class ClubCreateReq(val name: String)
            val req = try { call.receive<ClubCreateReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val details = try {
                onDb { clubs.createClub(uid, req.name) }
            } catch (e: ClubService.ClubException) {
                val status = when {
                    e.code == "already_in_club" -> HttpStatusCode.Conflict
                    e.code.startsWith("weight_required") -> HttpStatusCode.Conflict
                    e.code == "not_enough_coins" -> HttpStatusCode.Conflict
                    e.code == "name_empty" || e.code == "name_too_long" || e.code == "name_profanity" ->
                        HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/{id}/join") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val clubId = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val details = try {
                onDb { clubs.joinClub(uid, clubId) }
            } catch (e: ClubService.ClubException) {
                val status = when {
                    e.code == "already_in_club" -> HttpStatusCode.Conflict
                    e.code == "club_full" -> HttpStatusCode.Conflict
                    e.code == "recruitment_closed" -> HttpStatusCode.Conflict
                    e.code.startsWith("weight_required") -> HttpStatusCode.Conflict
                    e.code == "not_found" -> HttpStatusCode.NotFound
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/info") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            @Serializable data class ClubInfoReq(val info: String)
            val req = try { call.receive<ClubInfoReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val details = try {
                onDb { clubs.updateClubInfo(uid, req.info) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "not_in_club" -> HttpStatusCode.Conflict
                    "forbidden" -> HttpStatusCode.Forbidden
                    "info_too_long" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/settings") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            @Serializable
            data class ClubSettingsReq(
                val minJoinWeightKg: Double,
                val recruitingOpen: Boolean,
            )
            val req = try { call.receive<ClubSettingsReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val details = try {
                onDb { clubs.updateClubSettings(uid, req.minJoinWeightKg, req.recruitingOpen) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "not_in_club" -> HttpStatusCode.Conflict
                    "forbidden" -> HttpStatusCode.Forbidden
                    "invalid_min_weight" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/leave") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            try {
                onDb { clubs.leaveClub(uid) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "not_in_club" -> HttpStatusCode.Conflict
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(HttpStatusCode.OK)
        }

        post("/api/club/members/{id}/promote") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val targetId = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val details = try {
                onDb { clubs.promoteMember(uid, targetId) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "forbidden" -> HttpStatusCode.Forbidden
                    "not_in_club", "member_not_found" -> HttpStatusCode.NotFound
                    "invalid_role", "invalid_target" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/members/{id}/demote") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val targetId = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val details = try {
                onDb { clubs.demoteMember(uid, targetId) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "forbidden" -> HttpStatusCode.Forbidden
                    "not_in_club", "member_not_found" -> HttpStatusCode.NotFound
                    "invalid_role", "invalid_target" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/members/{id}/kick") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val targetId = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val details = try {
                onDb { clubs.kickMember(uid, targetId) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "forbidden" -> HttpStatusCode.Forbidden
                    "not_in_club", "member_not_found" -> HttpStatusCode.NotFound
                    "invalid_target" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        post("/api/club/members/{id}/appoint-president") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val targetId = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            val details = try {
                onDb { clubs.appointPresident(uid, targetId) }
            } catch (e: ClubService.ClubException) {
                val status = when (e.code) {
                    "forbidden" -> HttpStatusCode.Forbidden
                    "not_in_club", "member_not_found" -> HttpStatusCode.NotFound
                    "invalid_role", "invalid_target" -> HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                return@post call.respond(status, mapOf("error" to e.code))
            }
            call.respond(details.toDto())
        }

        // Daily baits
        post("/api/daily") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val res = onDb { fishing.giveDailyBaits(uid) }
                ?: return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "already claimed"))

            @Serializable
            data class DailyResp(val lures: List<LureDTO>, val currentLureId: Long?, val dailyStreak: Int)

            val lures = res.first.map { it.localized(language) }
            call.respond(DailyResp(lures, res.second, res.third))
        }

        post("/api/create-invoice") {
            // Telegram Stars is not part of browser play, even for a profile that
            // has a linked Telegram identity.
            if (call.resolveBrowserSession(env, browserSessions, touchIdle = false) != null) {
                return@post call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "payment_method_unavailable"),
                )
            }
            val req = try { call.receive<InvoiceReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val tgUser = try { TgWebAppAuth.verifyAndExtractUser(req.initData, env.botToken) }
                catch (_: Exception) { return@post call.respond(HttpStatusCode.Unauthorized) }
            val uid = onDb { fishing.ensureUserByTgId(tgUser.id) }
            val language = onDb { fishing.userLanguage(uid) }
            val packInfo = onDb { fishing.findPack(req.productId) }
            if (packInfo?.rodCode != null && onDb { fishing.hasRod(uid, packInfo.rodCode) }) {
                return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "rod_unlocked"))
            }
            val url = try { stars.createInvoiceLink(tgUser.id, req.productId, language) }
                catch (_: Exception) { return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "bad package")) }
            Metrics.counter("create_invoice_total", mapOf("pack" to req.productId))
            call.respond(InvoiceResp(url))
        }

        // Shop
        get("/api/shop") {
            val auth = call.authContext() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val uid = auth.userId
            val browserCatalog = auth.channel == AuthChannel.BROWSER || env.baitTesterIds != null
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val autoUntil = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.autoFishUntil] }
            val lockedRodCodes = onDb { fishing.listRods(uid) }.filterNot { it.unlocked }.map { it.code }.toSet()
            val items = onDb { fishing.listShop(language) }
                .map { cat ->
                    val packs = cat.packs
                        // Browser play is coins-only: the server builds the catalog,
                        // so packages without a coin price never reach a browser.
                        .filter { !browserCatalog || it.coinPrice != null }
                        .filter { it.rodCode == null || it.rodCode in lockedRodCodes }
                    ShopCategoryDTO(
                        cat.id,
                        cat.name,
                        packs.map { p ->
                            val until = if (p.id == "autofish") {
                                autoUntil?.takeIf { it.isAfter(Instant.now()) }?.toString()
                            } else null
                            ShopPackageDTO(
                                id = p.id,
                                name = p.name,
                                desc = p.desc,
                                price = p.price,
                                until = until,
                                originalPrice = p.originalPrice,
                                discountStart = p.discountStart?.toString(),
                                discountEnd = p.discountEnd?.toString(),
                                coinPrice = p.coinPrice,
                                rodCode = p.rodCode,
                                coinOnly = browserCatalog,
                                items = p.items.map { (lureName, qty) ->
                                    ShopPackageItemDTO(
                                        name = I18n.lure(lureName, language),
                                        qty = qty,
                                    )
                                },
                            )
                        }
                    )
                }
                .filter { it.packs.isNotEmpty() }
            call.respond(items)
        }

        post("/api/shop/{id}") {
            val auth = call.authContext() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val uid = auth.userId
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            if (auth.channel == AuthChannel.BROWSER) {
                Metrics.counter(
                    "shop_purchase_denied_total",
                    mapOf("pack" to id, "currency" to "stars", "reason" to "browser_channel"),
                )
                return@post call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "payment_method_unavailable"),
                )
            }
            log.info("shop purchase click userId={} pack={}", uid, id)
            Metrics.counter(
                "shop_purchase_click_total",
                mapOf("pack" to id, "currency" to "stars"),
            )
            val packInfo = onDb { fishing.findPack(id) }
            if (packInfo?.rodCode != null && onDb { fishing.hasRod(uid, packInfo.rodCode) }) {
                Metrics.counter(
                    "shop_purchase_denied_total",
                    mapOf("pack" to id, "currency" to "stars", "reason" to "rod_unlocked"),
                )
                return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "rod_unlocked"))
            }
            val paymentReq = if (!env.devMode) {
                try { call.receive<PaymentReq>() } catch (_: Exception) {
                    Metrics.counter(
                        "shop_purchase_denied_total",
                        mapOf("pack" to id, "currency" to "stars"),
                    )
                    return@post call.respond(HttpStatusCode.PaymentRequired)
                }
            } else try { call.receive<PaymentReq>() } catch (_: Exception) { null }
            val res = try {
                onDbTransaction {
                    if (paymentReq == null) {
                        fishing.buyPackage(uid, id).also { packInfo?.let { pack -> ReferralService.onPurchase(uid, pack) } }
                    } else {
                        PayService.grantOnce(uid, id, PayService.PaymentInfo(
                            providerChargeId = paymentReq.providerChargeId,
                            telegramChargeId = paymentReq.telegramChargeId,
                            amount = paymentReq.amount,
                            currency = paymentReq.currency,
                        ), fishing)
                    }
                }
            } catch (e: Exception) {
                Metrics.counter("shop_purchase_failed_total", mapOf("pack" to id, "currency" to "stars"))
                log.warn("shop purchase failed userId={} pack={} err={}", uid, id, e.message)
                return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "bad package"))
            } ?: return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "duplicate_payment"))
            Metrics.counter(
                "shop_purchase_complete_total",
                mapOf("pack" to id, "currency" to "stars"),
            )
            log.info("shop purchase success userId={} pack={}", uid, id)
            call.respond(ShopBuyResp(res.first, res.second))
        }

        post("/api/shop/{id}/play/complete") {
            val auth = call.authContext() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val uid = auth.userId
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            if (auth.channel == AuthChannel.BROWSER) {
                Metrics.counter(
                    "shop_purchase_denied_total",
                    mapOf("pack" to id, "currency" to "play", "reason" to "browser_channel"),
                )
                return@post call.respond(
                    HttpStatusCode.Forbidden,
                    mapOf("error" to "payment_method_unavailable"),
                )
            }
            val req = try { call.receive<PlayPurchaseReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            if (req.purchaseToken.isBlank()) {
                return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid_purchase"))
            }
            log.info(
                "play purchase complete userId={} pack={} clientOrderId={} purchaseTimeMillis={}",
                uid,
                id,
                req.orderId,
                req.purchaseTimeMillis,
            )
            Metrics.counter(
                "shop_purchase_click_total",
                mapOf("pack" to id, "currency" to "play"),
            )
            when (val result = playPurchases.completePurchase(uid, id, req.purchaseToken)) {
                is PlayPurchaseService.CompletionResult.Success -> {
                    Metrics.counter(
                        "shop_purchase_complete_total",
                        mapOf("pack" to id, "currency" to "play"),
                    )
                    call.respond(ShopBuyResp(result.lures, result.currentLureId))
                }
                PlayPurchaseService.CompletionResult.Duplicate -> {
                    Metrics.counter(
                        "shop_purchase_denied_total",
                        mapOf("pack" to id, "currency" to "play", "reason" to "duplicate_purchase"),
                    )
                    call.respond(HttpStatusCode.Conflict, mapOf("error" to "duplicate_purchase"))
                }
                is PlayPurchaseService.CompletionResult.Failure -> {
                    val status = when (result.code) {
                        "rod_unlocked",
                        "purchase_pending",
                        "purchase_cancelled",
                        -> HttpStatusCode.Conflict
                        "play_verification_unavailable" -> HttpStatusCode.ServiceUnavailable
                        else -> HttpStatusCode.BadRequest
                    }
                    Metrics.counter(
                        "shop_purchase_denied_total",
                        mapOf("pack" to id, "currency" to "play", "reason" to result.code),
                    )
                    log.warn("play purchase denied userId={} pack={} err={}", uid, id, result.code)
                    call.respond(status, mapOf("error" to result.code))
                }
            }
        }

        post("/api/shop/{id}/coins") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            log.info("coin shop purchase userId={} pack={}", uid, id)
            Metrics.counter(
                "coin_shop_purchase_click_total",
                mapOf("pack" to id, "currency" to "coins"),
            )
            val language = onDb { fishing.userLanguage(uid) }
            val result = try {
                onDb { fishing.buyPackageWithCoins(uid, id) }
            } catch (e: FishingService.NotEnoughCoinsException) {
                Metrics.counter(
                    "coin_shop_purchase_failed_total",
                    mapOf("pack" to id, "currency" to "coins", "reason" to "insufficient")
                )
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    CoinPurchaseError(
                        error = "not_enough_coins",
                        balance = e.balance,
                        required = e.required,
                    )
                )
            } catch (_: FishingService.CoinPurchaseUnavailableException) {
                Metrics.counter(
                    "coin_shop_purchase_failed_total",
                    mapOf("pack" to id, "currency" to "coins", "reason" to "unavailable")
                )
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "coin_purchase_unavailable")
                )
            } catch (e: Exception) {
                Metrics.counter(
                    "coin_shop_purchase_failed_total",
                    mapOf("pack" to id, "currency" to "coins", "reason" to "error")
                )
                log.warn("coin shop purchase failed userId={} pack={} err={}", uid, id, e.message)
                return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "bad package"))
            }
            val localized = result.first.map { it.localized(language) }
            Metrics.counter(
                "coin_shop_purchase_complete_total",
                mapOf("pack" to id, "currency" to "coins"),
            )
            log.info("coin shop purchase success userId={} pack={}", uid, id)
            call.respond(ShopBuyResp(localized, result.second))
        }

        get("/api/referrals") {
            Metrics.counter("referrals_get_total")
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val token = onDb { ReferralService.currentLink(uid) ?: ReferralService.generateLink(uid) }
            val invited = onDb { ReferralService.invited(uid) }.mapNotNull { onDb { fishing.displayName(it) } }
            val telegramLink = "https://t.me/${env.botName}?startapp=$token"
            val shareText = if (language == "ru") {
                "Присоединяйся к RiverKing: $telegramLink"
            } else {
                "Join RiverKing: $telegramLink"
            }
            @Serializable
            data class ReferralsResp(
                val token: String,
                val invited: List<String>,
                val link: String,
                val telegramLink: String,
                val androidShareText: String,
                val webFallbackLink: String,
            )
            call.respond(
                ReferralsResp(
                    token = token,
                    invited = invited,
                    link = telegramLink,
                    telegramLink = telegramLink,
                    androidShareText = shareText,
                    webFallbackLink = env.publicBaseUrl.trimEnd('/'),
                )
            )
        }

        post("/api/referrals") {
            Metrics.counter("referrals_post_total")
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val token = onDb { ReferralService.generateLink(uid) }
            val link = "https://t.me/${env.botName}?startapp=$token"
            val shareText = if (language == "ru") {
                "Присоединяйся к RiverKing: $link"
            } else {
                "Join RiverKing: $link"
            }
            @Serializable
            data class ReferralLinkResp(
                val token: String,
                val link: String,
                val telegramLink: String,
                val androidShareText: String,
                val webFallbackLink: String,
            )
            call.respond(
                ReferralLinkResp(
                    token = token,
                    link = link,
                    telegramLink = link,
                    androidShareText = shareText,
                    webFallbackLink = env.publicBaseUrl.trimEnd('/'),
                )
            )
        }

        get("/api/referrals/rewards") {
            Metrics.counter("referral_rewards_get_total")
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val rewards = onDb { ReferralService.pendingRewardsSimple(uid) }.map {
                val name = packName(it.packageId, language)
                    ?: if (it.packageId == "autofish_week") {
                        if (language == "en") "Auto Catch (week)" else "Автоловля (неделя)"
                    } else I18n.lure(it.packageId, language)
                ReferralRewardDTO(it.packageId, it.qty, name)
            }
            call.respond(rewards)
        }

        post("/api/referrals/rewards/claim") {
            Metrics.counter("referral_rewards_claim_total")
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val (lures, current) = onDb { ReferralService.claimAllRewards(uid, fishing) }
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val lures2 = lures.map { it.localized(language) }
            call.respond(ShopBuyResp(lures2, current))
        }

        post("/api/autofish/disable") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            onDb { fishing.disableAutoFish(uid) }
            call.respond(HttpStatusCode.NoContent)
        }

        get("/api/keepnet/inventory") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            if (!env.baitFishingEnabled) return@get call.respond(HttpStatusCode.NotFound)
            call.respond(onDbTransaction { KeepnetService.inventoryTx(uid) })
        }

        get("/api/fishing/forecast") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            if (!env.baitFishingEnabled) return@get call.respond(HttpStatusCode.NotFound)
            val site = call.request.queryParameters["locationId"]?.toLongOrNull()
            val lure = call.request.queryParameters["lureId"]?.toLongOrNull()
            if (site == null || lure == null) return@get call.respond(HttpStatusCode.BadRequest)
            val lang = fishingLanguage(uid)
            try {
                call.respond(onDb { fishing.forecast(uid, site, lure, lang) })
            } catch (e: SpecialEventService.SpecialEventException) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.code))
            } catch (_: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest)
            }
        }

        // Guide data
        get("/api/guide") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val data = onDb { fishing.guide(language) }
            call.respond(data)
        }

        get("/api/guide/event-locations") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 10) ?: 10
            val offset = call.request.queryParameters["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            call.respond(onDb { fishing.eventGuideLocations(language, limit, offset, ::eventAssetUrl) })
        }

        get("/api/stats/catch") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val period = call.request.queryParameters["period"] ?: "all"
            val zone = ZoneId.of("Europe/Belgrade")
            val since: Instant? = when (period) {
                "day" -> LocalDate.now(zone).atStartOfDay(zone).toInstant()
                "week" -> LocalDate.now(zone).minusDays(6).atStartOfDay(zone).toInstant()
                "month" -> LocalDate.now(zone).minusDays(29).atStartOfDay(zone).toInstant()
                else -> null
            }
            val (totalWeight, totalCount) = onDb { fishing.catchStatsTotal(uid, since) }
            val byRarity = onDb { fishing.catchStatsByRarity(uid, since) }

            @Serializable
            data class RarityStat(val rarity: String, val count: Long, val weight: Double)
            @Serializable
            data class CatchStatsResp(
                val totalWeight: Double,
                val totalCount: Long,
                val byRarity: List<RarityStat>,
            )
            call.respond(
                CatchStatsResp(
                    totalWeight = totalWeight,
                    totalCount = totalCount,
                    byRarity = byRarity.map { RarityStat(it.rarity, it.count, it.weight) },
                )
            )
        }

        // Change location
        post("/api/location/{id}") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            try {
                onDb { fishing.setLocation(uid, id) }
                call.respond(HttpStatusCode.NoContent)
            } catch (e: SpecialEventService.SpecialEventException) {
                call.respond(HttpStatusCode.Forbidden, mapOf("error" to e.code))
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.Forbidden, mapOf("error" to (e.message ?: "locked")))
            } catch (e: IllegalStateException) {
                call.respond(HttpStatusCode.NotFound, mapOf("error" to (e.message ?: "bad location")))
            }
        }

        // Automated command-style cast is available only to the operator-provisioned bot roster.
        post("/api/bot/cast") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val isBot = onDbTransaction {
                AuthIdentities.select {
                    (AuthIdentities.userId eq uid) and (AuthIdentities.provider eq service.GameplayBotAccounts.PROVIDER)
                }.any() && Users.select { Users.id eq uid }.single()[Users.registrationSource] == "bot"
            }
            if (!isBot) return@post call.respond(HttpStatusCode.Forbidden)
            try {
                call.respond(botCasts.cast(uid))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = e.message ?: "cast_failed"
                Metrics.counter("bot_cast_failed_total", mapOf("reason" to error))
                call.respond(HttpStatusCode.Conflict, mapOf("error" to error))
            }
        }

        // Start cast: consume lure and validate
        post("/api/start-cast") {
            val started = System.nanoTime()
            var channel: AuthChannel? = null
            var outcome: FishingNetworkMetrics.Result? = FishingNetworkMetrics.Result.ERROR
            try {
                val auth = call.authContext()
                if (auth == null) {
                    outcome = FishingNetworkMetrics.Result.UNAUTHORIZED
                    return@post call.respond(HttpStatusCode.Unauthorized)
                }
                channel = auth.channel
                if (env.baitFishingEnabled) {
                    outcome = FishingNetworkMetrics.Result.REJECTED
                    return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "fishing_v2_required"))
                }
                val includeArtHint = call.request.queryParameters["artHint"] == "1"
                val result = onDb { fishing.startCast(auth.userId, includeArtHint) }
                call.respond(result)
                outcome = FishingNetworkMetrics.Result.OK
            } catch (e: kotlinx.coroutines.CancellationException) {
                outcome = null
                throw e
            } catch (e: SpecialEventService.SpecialEventException) {
                if (channel == null) throw e
                outcome = FishingNetworkMetrics.Result.REJECTED
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.code))
            } catch (e: IllegalArgumentException) {
                if (channel == null) throw e
                outcome = FishingNetworkMetrics.Result.REJECTED
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "bad lure")))
            } catch (e: Exception) {
                if (channel == null) throw e
                call.respond(HttpStatusCode.TooManyRequests, mapOf("error" to (e.message ?: "rate limit")))
            } finally {
                outcome?.let { FishingNetworkMetrics.recordStart(channel, it, System.nanoTime() - started) }
            }
        }

        // Hook result: determine if fish can be caught
        post("/api/hook") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val req = call.receive<HookReq>()
            val res = try {
                onDb { fishing.hook(uid, req.wait, req.reaction, applyBeginnerProtection = false) }
            } catch (e: Exception) {
                log.warn(
                    "hook failed userId={} wait={} reaction={} err={}",
                    uid,
                    req.wait,
                    req.reaction,
                    e.message
                )
                return@post call.respond(
                    HttpStatusCode.TooManyRequests,
                    mapOf("error" to (e.message ?: "rate limit"))
                )
            }
            Metrics.counter(
                "hook_total",
                mapOf("result" to if (res.success) "caught" else "escaped")
            )
            val localizedHookedFish = res.hookedFish?.let { fish ->
                fish.copy(
                    fish = I18n.fish(fish.fish, language),
                    location = I18n.location(fish.location, language),
                )
            }
            call.respond(res.copy(hookedFish = localizedHookedFish))
        }

        // Cast result / finalize catch
        post("/api/cast") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val req = call.receive<CastReq>()
            val res = try {
                onDb {
                    fishing.cast(
                        uid,
                        req.wait,
                        req.reaction,
                        req.success,
                        applyBeginnerProtection = false,
                    )
                }
            } catch (e: Exception) {
                log.warn(
                    "cast failed userId={} wait={} reaction={} err={}",
                    uid,
                    req.wait,
                    req.reaction,
                    e.message
                )
                return@post call.respond(
                    HttpStatusCode.TooManyRequests,
                    mapOf("error" to (e.message ?: "rate limit"))
                )
            }
            log.info(
                "cast userId={} wait={} reaction={} caught={} fish={} weight={} location={} rarity={}",
                uid,
                req.wait,
                req.reaction,
                res.caught,
                res.catch?.fish,
                res.catch?.weight,
                res.catch?.location,
                res.catch?.rarity
            )
            Metrics.counter("cast_total", mapOf("caught" to res.caught.toString()))
            val localizedCatch = res.catch?.let { c ->
                Metrics.counter(
                    "fish_caught_total",
                    mapOf(
                        "fish" to c.fish,
                        "location" to c.location,
                        "rarity" to c.rarity
                    )
                )
                Metrics.gauge(
                    "catch_weight_kg",
                    c.weight,
                    mapOf(
                        "fish" to c.fish,
                        "location" to c.location,
                        "rarity" to c.rarity
                    )
                )
                localizedCatch(c, language)
            }
            val localizedUnlocked = if (res.unlockedLocations.isEmpty()) {
                emptyList()
            } else {
                res.unlockedLocations.map { I18n.location(it, language) }
            }
            val localizedRods = if (res.unlockedRods.isEmpty()) {
                emptyList()
            } else {
                res.unlockedRods.map { I18n.rod(it, language) }
            }
            val localizedQuestUpdates = if (res.questUpdates.isEmpty()) {
                emptyList()
            } else {
                QuestService.localizeUpdates(res.questUpdates, language)
            }
            call.respond(
                res.copy(
                    catch = localizedCatch,
                    unlockedLocations = localizedUnlocked,
                    unlockedRods = localizedRods,
                    questUpdates = localizedQuestUpdates,
                )
            )
        }

        get("/api/catches/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val catchId = call.parameters["id"]?.toLongOrNull()
                ?: return@get call.respond(HttpStatusCode.BadRequest)
            val catch = onDb { fishing.catchById(uid, catchId) }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            call.respond(localizedCatch(catch, language))
        }

        get("/api/catches/{id}/card") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val catchId = call.parameters["id"]?.toLongOrNull()
                ?: return@get call.respond(HttpStatusCode.BadRequest)
            val catch = onDb { fishing.catchById(uid, catchId) }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val fishName = I18n.fishDisplayName(catch.fish, language)
            val location = onDb { fishing.catchLocationPresentation(catch.id, catch.location, language) }
            val locationName = location.name
            val caughtAt = catch.at?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }
            val locationBackgroundFile = eventAssetFile(location.imagePath)
            val image = generateCatchImage(
                catch.fish,
                catch.location,
                fishName,
                locationName,
                catch.weight,
                catch.rarity,
                language,
                anglerName = catch.user,
                caughtAt = caughtAt,
                locationBackgroundFile = locationBackgroundFile,
                locationBackgroundResourcePath = eventAssetResourcePath(location.imagePath),
            ) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondBytes(image, ContentType.Image.PNG)
        }

        post("/api/catches/{id}/send") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val tgId = onDb { fishing.userTgId(uid) }
                ?: return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "telegram_only"))
            val catchId = call.parameters["id"]?.toLongOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            val catch = onDb { fishing.catchById(uid, catchId) }
                ?: return@post call.respond(HttpStatusCode.NotFound)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val fishName = I18n.fishDisplayName(catch.fish, language)
            val location = onDb { fishing.catchLocationPresentation(catch.id, catch.location, language) }
            val locationName = location.name
            val caughtAt = catch.at?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }
            val captionBase = buildCatchCaption(
                lang = language,
                fishName = fishName,
                rarity = catch.rarity,
                weightKg = catch.weight,
                locationName = locationName,
            )
            val caption = appendCatchTags(captionBase, catch)
            val locationBackgroundFile = eventAssetFile(location.imagePath)
            val image = generateCatchImage(
                catch.fish,
                catch.location,
                fishName,
                locationName,
                catch.weight,
                catch.rarity,
                language,
                anglerName = catch.user,
                caughtAt = caughtAt,
                locationBackgroundFile = locationBackgroundFile,
                locationBackgroundResourcePath = eventAssetResourcePath(location.imagePath),
            )
            try {
                if (image != null) {
                    bot.sendPhoto(tgId, image, caption)
                } else {
                    bot.sendMessage(tgId, caption)
                }
            } catch (e: Exception) {
                log.error("send catch card failed uid={} catchId={}", uid, catchId, e)
                return@post call.respond(HttpStatusCode.BadGateway, mapOf("error" to "send_failed"))
            }
            Metrics.counter("catch_share_total", mapOf("result" to "ok"))
            call.respond(HttpStatusCode.Accepted)
        }

        // Change lure
        post("/api/lure/{id}") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            try {
                onDb { fishing.setLure(uid, id) }
                call.respond(HttpStatusCode.NoContent)
            } catch (e: Exception) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "bad lure")))
            }
        }

        // Change rod
        post("/api/rod/{id}") {
            val uid = call.requireUserId() ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest)
            try {
                onDb { fishing.setRod(uid, id) }
                call.respond(HttpStatusCode.NoContent)
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "bad rod")))
            }
        }

        // Ratings - personal
        get("/api/ratings/personal/location/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val idParam = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val locationId = if (idParam.equals("all", ignoreCase = true)) {
                null
            } else {
                idParam.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            }
            val period = call.request.queryParameters["period"] ?: "all"
            val asc = call.request.queryParameters["order"] == "asc"
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val res = onDb { fishing.personalTopByLocation(uid, locationId, period, asc) }.map { c ->
                c.copy(
                    fish = I18n.fish(c.fish, language),
                    location = I18n.location(c.location, language)
                )
            }
            call.respond(res)
        }

        get("/api/ratings/personal/species/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val idParam = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val fishId = if (idParam.equals("all", ignoreCase = true)) {
                null
            } else {
                idParam.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            }
            val period = call.request.queryParameters["period"] ?: "all"
            val asc = call.request.queryParameters["order"] == "asc"
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val res = onDb { fishing.personalTopBySpecies(uid, fishId, period, asc) }.map { c ->
                c.copy(
                    fish = I18n.fish(c.fish, language),
                    location = I18n.location(c.location, language)
                )
            }
            call.respond(res)
        }

        // Ratings - global
        get("/api/ratings/global/location/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val idParam = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val locationId = if (idParam.equals("all", ignoreCase = true)) {
                null
            } else {
                idParam.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            }
            val period = call.request.queryParameters["period"] ?: "all"
            val asc = call.request.queryParameters["order"] == "asc"
            val res = onDb { fishing.globalTopByLocation(locationId, period, asc) }.map { c ->
                c.copy(
                    fish = I18n.fish(c.fish, language),
                    location = I18n.location(c.location, language)
                )
            }
            call.respond(res)
        }

        get("/api/ratings/global/species/{id}") {
            val uid = call.requireUserId() ?: return@get call.respond(HttpStatusCode.Unauthorized)
            val language = onDbTransaction { Users.select { Users.id eq uid }.single()[Users.language] }
            val idParam = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val fishId = if (idParam.equals("all", ignoreCase = true)) {
                null
            } else {
                idParam.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
            }
            val period = call.request.queryParameters["period"] ?: "all"
            val asc = call.request.queryParameters["order"] == "asc"
            val res = onDb { fishing.globalTopBySpecies(fishId, period, asc) }.map { c ->
                c.copy(
                    fish = I18n.fish(c.fish, language),
                    location = I18n.location(c.location, language)
                )
            }
            call.respond(res)
        }
    }

    if (env.baitTesterIds == null) browserRoutes(env, fishing, browserSessions) { tryStartupProfile(AuthContext(it, AuthChannel.BROWSER)) }
}
