package service

import db.AchievementProgress
import db.Achievements
import db.Catches
import db.Fish
import db.LocationFishWeights
import db.Locations
import db.RatingPrizes
import db.SpecialEventPrizes
import db.UserPrizes
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.count
import org.jetbrains.exposed.sql.innerJoin
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.transactions.TransactionManager
import util.Metrics
import java.time.Instant
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.exposed.sql.sum

@Serializable
data class AchievementDTO(
    val code: String,
    val name: String,
    val description: String,
    val level: String,
    val levelIndex: Int,
    val progress: Double,
    val target: Int,
    val progressLabel: String,
    val targetLabel: String,
    val claimable: Boolean,
)

@Serializable
data class AchievementRewardDTO(
    val code: String,
    val rewards: List<PrizeSpec>,
)

@Serializable
data class AchievementUnlock(
    val code: String,
    val newLevelIndex: Int,
)

object AchievementService {
    private data class AchievementDefinition(
        val code: String,
        val nameRu: String,
        val nameEn: String,
        val descRu: String,
        val descEn: String,
        val thresholds: List<Int>,
        val rewards: List<PrizeSpec>,
        val progress: (Long) -> Double,
        val isRelevantCatch: (CatchContext) -> Boolean = { true },
        val locationId: Long? = null,
    )

    private data class CatchContext(
        val fishName: String?,
        val rarity: String?,
        val locationId: Long?,
    )

    private data class LocationAchievementData(
        val code: String,
        val locationId: Long,
        val locationName: String,
        val fishCount: Int,
        val waters: Set<String>,
    )

    private const val GOLDFISH_COLLECTOR_CODE = "goldfish_collector"
    private const val KOI_COLLECTOR_CODE = "koi_collector"
    private const val SIMPLE_FISHER_CODE = "simple_fisher"
    private const val UNCOMMON_FISHER_CODE = "uncommon_fisher"
    private const val RARE_FISHER_CODE = "rare_fisher"
    private const val EPIC_FISHER_CODE = "epic_fisher"
    private const val MYTHIC_FISHER_CODE = "mythic_fisher"
    private const val LEGENDARY_FISHER_CODE = "legendary_fisher"
    private const val TRAVELER_CODE = "traveler"
    private const val TROPHY_HUNTER_CODE = "trophy_hunter"
    private const val TOURNAMENT_WINNER_CODE = "tournament_winner"
    private const val EVENT_LAUREATE_CODE = "event_laureate"
    private const val DAILY_RATING_STAR_CODE = "daily_rating_star"
    private data class LocationStats(val fishCount: Int, val waters: Set<String>)
    private data class LocationAchievementConfig(val code: String, val name: String, val stats: LocationStats)
    private data class AchievementProgressSnapshot(val rowId: Long, val level: Int, val claimedLevel: Int)
    private data class AchievementListState(
        val progressByCode: Map<String, Double>,
        val progressRowsByCode: Map<String, AchievementProgressSnapshot>,
    )

    private val locationAchievementConfigs = listOf(
        LocationAchievementConfig("pond_all_fish", "Пруд", LocationStats(fishCount = 49, waters = setOf("fresh"))),
        LocationAchievementConfig("swamp_all_fish", "Болото", LocationStats(fishCount = 17, waters = setOf("fresh"))),
        LocationAchievementConfig("river_all_fish", "Река", LocationStats(fishCount = 32, waters = setOf("fresh"))),
        LocationAchievementConfig("lake_all_fish", "Озеро", LocationStats(fishCount = 30, waters = setOf("fresh"))),
        LocationAchievementConfig("lotus_lake_all_fish", "Озеро лотосов", LocationStats(fishCount = 47, waters = setOf("fresh"))),
        LocationAchievementConfig("reservoir_all_fish", "Водохранилище", LocationStats(fishCount = 27, waters = setOf("fresh"))),
        LocationAchievementConfig("mountain_river_all_fish", "Горная река", LocationStats(fishCount = 24, waters = setOf("fresh"))),
        LocationAchievementConfig("river_delta_all_fish", "Дельта реки", LocationStats(fishCount = 49, waters = setOf("fresh", "salt"))),
        LocationAchievementConfig("sea_coast_all_fish", "Прибрежье моря", LocationStats(fishCount = 37, waters = setOf("salt"))),
        LocationAchievementConfig("amazon_riverbed_all_fish", "Русло Амазонки", LocationStats(fishCount = 46, waters = setOf("fresh"))),
        LocationAchievementConfig("igapo_all_fish", "Игапо, затопленный лес", LocationStats(fishCount = 47, waters = setOf("fresh"))),
        LocationAchievementConfig("mangroves_all_fish", "Мангровые заросли", LocationStats(fishCount = 43, waters = setOf("salt"))),
        LocationAchievementConfig("coral_flats_all_fish", "Коралловые отмели", LocationStats(fishCount = 42, waters = setOf("salt"))),
        LocationAchievementConfig("fjord_all_fish", "Фьорд", LocationStats(fishCount = 27, waters = setOf("salt"))),
        LocationAchievementConfig("open_ocean_all_fish", "Открытый океан", LocationStats(fishCount = 33, waters = setOf("salt"))),
    )

    private val koiFishNames = listOf(
        "Карп кои (Кохаку)",
        "Карп кои (Тайсё Сансёку)",
        "Карп кои (Сёва Сансёку)",
        "Карп кои (Уцуримоно)",
        "Карп кои (Бэкко)",
        "Карп кои (Тантё)",
        "Карп кои (Асаги)",
        "Карп кои (Сюсуй)",
        "Карп кои (Коромо)",
        "Карп кои (Кингинрин)",
        "Карп кои (Каваримоно)",
        "Карп кои (Огон)",
        "Карп кои (Хикари-моёмоно)",
        "Карп кои (Госики)",
        "Карп кои (Кумонрю)",
        "Карп кои (Дойцу-гои)",
        "Карп кои (Кудзяку)",
        "Карп кои (Отиба Сигурэ)",
        "Карп кои (Мидори-гои)",
        "Карп кои (Сорагои)",
        "Карп кои (Карасигои)",
        "Карп кои (Хадзиро)",
        "Карп кои (Ки Уцури)",
        "Карп кои (Хи Уцури)",
        "Карп кои (Платиновый Огон)",
        "Карп кои (Бэни Кикокурю)",
        "Карп кои (Кикусуй)",
        "Карп кои (Кин Ки Уцури)",
        "Карп кои (Ака Мацуба)",
        "Карп кои (Хирэнага Харивакэ)",
    )

    private val goldfishNames = setOf(
        "Рыбка золотая (Обыкновенная)",
        "Рыбка золотая (Шубункин лондонский)",
        "Рыбка золотая (Шубункин бристольский)",
        "Рыбка золотая (Комета)",
        "Рыбка золотая (Дзикин)",
        "Рыбка золотая (Вакин)",
        "Рыбка золотая (Веерохвост)",
        "Рыбка золотая (Жемчужинка)",
        "Рыбка золотая (Рюкин)",
        "Рыбка золотая (Вуалехвост)",
        "Рыбка золотая (Телескоп чёрный)",
        "Рыбка золотая (Телескоп)",
        "Рыбка золотая (Бабочка)",
        "Рыбка золотая (Оранда)",
        "Рыбка золотая (Красная шапочка)",
        "Рыбка золотая (Тосакин)",
        "Рыбка золотая (Львиноголовка)",
        "Рыбка золотая (Ранчу)",
        "Рыбка золотая (Водяные глазки)",
        "Рыбка золотая (Звездочёт)",
        "Рыбка золотая (Помпон)",
    )

    private val koiRewards = listOf(
        PrizeSpec(pack = "", qty = 0),
        PrizeSpec(pack = "fresh_topup_s", qty = 1),
        PrizeSpec(pack = "fresh_stock_m", qty = 1),
        PrizeSpec(pack = "fresh_crate_l", qty = 1),
        PrizeSpec(pack = "autofish", qty = 1),
    )

    private val simpleFisherThresholds = listOf(0, 10, 100, 500, 1000)
    private val uncommonFisherThresholds = listOf(0, 5, 50, 250, 500)
    private val rareFisherThresholds = listOf(0, 3, 30, 150, 300)
    private val epicFisherThresholds = listOf(0, 1, 20, 100, 200)
    private val mythicFisherThresholds = listOf(0, 1, 10, 50, 100)
    private val legendaryFisherThresholds = listOf(0, 1, 5, 25, 50)
    private val travelerThresholds = listOf(1, 3, 6, 10, 15)
    private val trophyHunterThresholds = listOf(0, 1, 10, 100, 1000)
    private fun collectionThresholds(size: Int) = listOf(
        0, 1,
        ceil(size * 3 / 16.0).toInt(),
        ceil(size / 2.0).toInt(),
        size,
    )
    private val tournamentWinnerThresholds = listOf(0, 1, 5, 25, 50)
    private val eventLaureateThresholds = listOf(0, 1, 3, 6, 10)
    private val dailyRatingStarThresholds = listOf(0, 1, 10, 50, 100)
    private val simpleFisherRewards = listOf(
        PrizeSpec(pack = "", qty = 0),
        PrizeSpec(pack = "fresh_topup_s", qty = 1),
        PrizeSpec(pack = "fresh_stock_m", qty = 1),
        PrizeSpec(pack = "fresh_crate_l", qty = 1),
        PrizeSpec(pack = "salt_crate_l", qty = 1),
    )
    private val travelerRewards = listOf(
        PrizeSpec(pack = "", qty = 0),
        PrizeSpec(pack = "fresh_topup_s", qty = 1),
        PrizeSpec(pack = "fresh_stock_m", qty = 1),
        PrizeSpec(pack = "fresh_crate_l", qty = 1),
        PrizeSpec(pack = "salt_crate_l", qty = 1),
    )

    private val baseDefinitions = listOf(
        AchievementDefinition(
            code = SIMPLE_FISHER_CODE,
            nameRu = "Простой рыбак",
            nameEn = "Simple Fisher",
            descRu = "Наловите рыб простой редкости",
            descEn = "Catch common rarity fish",
            thresholds = simpleFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::commonCatchCount,
            isRelevantCatch = { it.rarity == "common" },
        ),
        AchievementDefinition(
            code = UNCOMMON_FISHER_CODE,
            nameRu = "Непростой рыбак",
            nameEn = "Uncommon Fisher",
            descRu = "Наловите рыб необычной редкости",
            descEn = "Catch uncommon rarity fish",
            thresholds = uncommonFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::uncommonCatchCount,
            isRelevantCatch = { it.rarity == "uncommon" },
        ),
        AchievementDefinition(
            code = RARE_FISHER_CODE,
            nameRu = "Редкий рыбак",
            nameEn = "Rare Fisher",
            descRu = "Наловите редких рыб",
            descEn = "Catch rare fish",
            thresholds = rareFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::rareCatchCount,
            isRelevantCatch = { it.rarity == "rare" },
        ),
        AchievementDefinition(
            code = EPIC_FISHER_CODE,
            nameRu = "Эпичный рыбак",
            nameEn = "Epic Fisher",
            descRu = "Наловите рыб эпической редкости",
            descEn = "Catch epic rarity fish",
            thresholds = epicFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::epicCatchCount,
            isRelevantCatch = { it.rarity == "epic" },
        ),
        AchievementDefinition(
            code = MYTHIC_FISHER_CODE,
            nameRu = "Мифический рыбак",
            nameEn = "Mythic Fisher",
            descRu = "Наловите рыб мифической редкости",
            descEn = "Catch mythic rarity fish",
            thresholds = mythicFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::mythicCatchCount,
            isRelevantCatch = { it.rarity == "mythic" },
        ),
        AchievementDefinition(
            code = LEGENDARY_FISHER_CODE,
            nameRu = "Легендарный рыбак",
            nameEn = "Legendary Fisher",
            descRu = "Наловите рыб легендарной редкости",
            descEn = "Catch legendary rarity fish",
            thresholds = legendaryFisherThresholds,
            rewards = simpleFisherRewards,
            progress = ::legendaryCatchCount,
            isRelevantCatch = { it.rarity == "legendary" },
        ),
        AchievementDefinition(
            code = TRAVELER_CODE,
            nameRu = "Путешественник",
            nameEn = "Traveler",
            descRu = "Откройте все локации",
            descEn = "Unlock every location",
            thresholds = travelerThresholds,
            rewards = travelerRewards,
            progress = ::unlockedLocationsCount,
        ),
        AchievementDefinition(
            code = TROPHY_HUNTER_CODE,
            nameRu = "Охотник за трофеями",
            nameEn = "Trophy Hunter",
            descRu = "Поймайте самую крупную рыбу",
            descEn = "Land your heaviest fish yet",
            thresholds = trophyHunterThresholds,
            rewards = simpleFisherRewards,
            progress = ::heaviestCatchKg,
        ),
        AchievementDefinition(
            code = KOI_COLLECTOR_CODE,
            nameRu = "Коллекционер Кои",
            nameEn = "Koi Collector",
            descRu = "Поймайте все ${koiFishNames.size} разновидностей кои",
            descEn = "Catch all ${koiFishNames.size} koi varieties",
            thresholds = collectionThresholds(koiFishNames.size),
            rewards = koiRewards,
            progress = { collectionCatchCount(it, koiFishNames) },
            isRelevantCatch = { koiFishNames.contains(it.fishName) },
        ),
        AchievementDefinition(
            code = GOLDFISH_COLLECTOR_CODE,
            nameRu = "Коллекционер золотых рыбок",
            nameEn = "Goldfish Collector",
            descRu = "Соберите коллекцию золотых рыбок (${goldfishNames.size} разновидность)",
            descEn = "Catch all ${goldfishNames.size} goldfish varieties",
            thresholds = collectionThresholds(goldfishNames.size),
            rewards = koiRewards,
            progress = { collectionCatchCount(it, goldfishNames) },
            isRelevantCatch = { it.fishName in goldfishNames },
        ),
        AchievementDefinition(
            code = TOURNAMENT_WINNER_CODE,
            nameRu = "Призёр турниров",
            nameEn = "Tournament Laureate",
            descRu = "Попадите в призовые места в турнирах",
            descEn = "Place in the prize slots of tournaments",
            thresholds = tournamentWinnerThresholds,
            rewards = koiRewards,
            progress = ::tournamentPrizeCount,
            isRelevantCatch = { false },
        ),
        AchievementDefinition(
            code = EVENT_LAUREATE_CODE,
            nameRu = "Призёр событий",
            nameEn = "Event Laureate",
            descRu = "Попадите в призы хотя бы одной категории события",
            descEn = "Place in at least one event prize category",
            thresholds = eventLaureateThresholds,
            rewards = koiRewards,
            progress = ::eventPrizeEventCount,
            isRelevantCatch = { false },
        ),
        AchievementDefinition(
            code = DAILY_RATING_STAR_CODE,
            nameRu = "Звезда ежедневных рейтингов",
            nameEn = "Daily Ranking Star",
            descRu = "Получайте награды в ежедневных рейтингах",
            descEn = "Earn rewards in daily rankings",
            thresholds = dailyRatingStarThresholds,
            rewards = koiRewards,
            progress = ::dailyRatingPrizeCount,
            isRelevantCatch = { false },
        ),
    )

    private val definitions: List<AchievementDefinition> by lazy {
        baseDefinitions + buildLocationAchievements()
    }

    private inline fun <T> inTxn(crossinline block: () -> T): T {
        val current = TransactionManager.currentOrNull()
        return if (current == null) transaction { block() } else block()
    }

    fun seed() = inTxn {
        definitions.forEach { def ->
            Achievements.insertIgnore { row ->
                row[code] = def.code
                row[nameRu] = def.nameRu
                row[nameEn] = def.nameEn
                row[descRu] = def.descRu
                row[descEn] = def.descEn
            }
            if (def.code == KOI_COLLECTOR_CODE) {
                Achievements.update({ Achievements.code eq def.code }) {
                    it[descRu] = def.descRu
                    it[descEn] = def.descEn
                }
            }
        }
    }

    private fun definitionFor(code: String): AchievementDefinition? = definitions.find { it.code == code }

    private fun locationAchievementData(): List<LocationAchievementData> = inTxn {
        val idsByName = Locations.slice(Locations.id, Locations.name)
            .selectAll()
            .associate { row -> row[Locations.name] to row[Locations.id].value }

        val fishCounts = mutableMapOf<Long, MutableSet<Long>>()
        val watersByLocation = mutableMapOf<Long, MutableSet<String>>()
        (LocationFishWeights innerJoin Fish)
            .slice(LocationFishWeights.locationId, LocationFishWeights.fishId, Fish.water)
            .selectAll()
            .forEach { row ->
                val locId = row[LocationFishWeights.locationId].value
                fishCounts.getOrPut(locId) { mutableSetOf() }.add(row[LocationFishWeights.fishId].value)
                watersByLocation.getOrPut(locId) { mutableSetOf() }.add(row[Fish.water])
            }

        locationAchievementConfigs.mapNotNull { (code, name, stats) ->
            val id = idsByName[name] ?: return@mapNotNull null
            LocationAchievementData(
                code = code,
                locationId = id,
                locationName = name,
                fishCount = fishCounts[id]?.size ?: stats.fishCount,
                waters = watersByLocation[id] ?: stats.waters,
            )
        }
    }

    private fun locationThresholds(fishCount: Int): List<Int> {
        val bronze = 1
        val silver = ceil(fishCount * 0.35).toInt().coerceAtMost(fishCount)
        val gold = ceil(fishCount * 0.7).toInt().coerceAtMost(fishCount)
        return listOf(0, bronze, silver, gold, fishCount)
    }

    private fun locationRewards(waters: Set<String>): List<PrizeSpec> {
        val boosterPack = if (waters.all { it == "fresh" }) "fresh_boost_l" else "salt_boost_l"
        return simpleFisherRewards.dropLast(1) + listOf(PrizeSpec(pack = boosterPack, qty = 1))
    }

    private fun buildLocationAchievements(): List<AchievementDefinition> = locationAchievementData().map { loc ->
        val locNameEn = I18n.location(loc.locationName, "en")
        val thresholds = locationThresholds(loc.fishCount)
        val rewards = locationRewards(loc.waters)
        AchievementDefinition(
            code = loc.code,
            nameRu = "Исследователь: ${loc.locationName}",
            nameEn = "Explorer: $locNameEn",
            descRu = "Откройте всех рыб в локации «${loc.locationName}»",
            descEn = "Discover every fish in $locNameEn",
            thresholds = thresholds,
            rewards = rewards,
            progress = { userId -> uniqueFishCaughtAtLocation(userId, loc.locationId) },
            isRelevantCatch = { ctx -> ctx.locationId == loc.locationId },
            locationId = loc.locationId,
        )
    }

    private fun achievementId(definition: AchievementDefinition): Long = inTxn {
        Achievements.select { Achievements.code eq definition.code }
            .single()[Achievements.id].value
    }

    private fun levelIndex(thresholds: List<Int>, progress: Double): Int {
        var level = 0
        thresholds.forEachIndexed { index, threshold ->
            if (progress >= threshold) level = index
        }
        return level
    }

    // An expanded collection must keep earned tiers, including rewards awaiting a claim.
    private fun AchievementDefinition.earnedLevel(progress: Double, stored: Int, claimed: Int): Int {
        val reached = levelIndex(thresholds, progress)
        return when (code) {
            TRAVELER_CODE, KOI_COLLECTOR_CODE, GOLDFISH_COLLECTOR_CODE, "pond_all_fish" -> maxOf(reached, stored, claimed).coerceAtMost(thresholds.lastIndex)
            else -> reached
        }
    }

    private fun ensureProgressRow(userId: Long, definition: AchievementDefinition): Long = inTxn {
        val achievementId = achievementId(definition)
        val existing = AchievementProgress.select {
            (AchievementProgress.userId eq userId) and (AchievementProgress.achievementId eq achievementId)
        }.singleOrNull()
        if (existing != null) return@inTxn existing[AchievementProgress.id]
        AchievementProgress.insertIgnore { row ->
            row[AchievementProgress.userId] = userId
            row[AchievementProgress.achievementId] = achievementId
            row[level] = 0
            row[claimedLevel] = 0
            row[updatedAt] = Instant.now()
        } get AchievementProgress.id
    }.value

    private fun progress(
        userId: Long,
        language: String,
        definition: AchievementDefinition,
        state: AchievementListState? = null,
    ): AchievementDTO {
        val langIsRu = language.lowercase().startsWith("ru")
        val progressValue = state?.progressByCode?.get(definition.code) ?: definition.progress(userId)
        val roundedProgress = roundForDisplay(definition.code, progressValue)
        val progressRow = state?.progressRowsByCode?.get(definition.code)
        val rowId = progressRow?.rowId ?: ensureProgressRow(userId, definition)
        val (claimed, storedLevel) = if (progressRow != null) {
            progressRow.claimedLevel to progressRow.level
        } else {
            inTxn {
                AchievementProgress.select { AchievementProgress.id eq rowId }
                    .singleOrNull()
                    ?.let { it[AchievementProgress.claimedLevel] to it[AchievementProgress.level] }
                    ?: (0 to 0)
            }
        }
        val level = definition.earnedLevel(progressValue, storedLevel, claimed)
        val uiLevel = minOf(level, 4)
        val target = definition.thresholds.getOrNull(level + 1) ?: definition.thresholds.last()
        val displayTarget = if (definition.code.endsWith("_all_fish")) {
            definition.thresholds.last()
        } else {
            target
        }
        if (level > storedLevel) {
            inTxn {
                AchievementProgress.update({ (AchievementProgress.id eq rowId) and (AchievementProgress.level less level) }) {
                    it[AchievementProgress.level] = level
                    it[AchievementProgress.updatedAt] = Instant.now()
                }
            }
        }
        return AchievementDTO(
            code = definition.code,
            name = if (langIsRu) definition.nameRu else definition.nameEn,
            description = if (langIsRu) definition.descRu else definition.descEn,
            level = levelLabel(uiLevel, langIsRu),
            levelIndex = uiLevel,
            progress = roundedProgress,
            target = displayTarget,
            progressLabel = formatAchievementValue(definition.code, roundedProgress, langIsRu),
            targetLabel = formatAchievementValue(definition.code, displayTarget.toDouble(), langIsRu),
            claimable = level > claimed,
        )
    }

    fun list(userId: Long, language: String): List<AchievementDTO> = inTxn {
        val defs = definitions
        val state = achievementListState(userId, defs)
        defs.map { progress(userId, language, it, state) }
    }

    fun claim(userId: Long, code: String): AchievementRewardDTO? {
        val definition = definitionFor(code) ?: return null
        val progressValue = definition.progress(userId)
        val rowId = ensureProgressRow(userId, definition)
        val (claimed, storedLevel) = inTxn {
            AchievementProgress.select { AchievementProgress.id eq rowId }.single().let { row ->
                row[AchievementProgress.claimedLevel] to row[AchievementProgress.level]
            }
        }
        val currentLevel = definition.earnedLevel(progressValue, storedLevel, claimed)
        if (currentLevel <= claimed) return null
        val changed = inTxn {
            AchievementProgress.update({
                (AchievementProgress.id eq rowId) and
                    (AchievementProgress.claimedLevel eq claimed) and
                    (AchievementProgress.level eq storedLevel)
            }) {
                it[AchievementProgress.claimedLevel] = currentLevel
                it[AchievementProgress.level] = maxOf(storedLevel, currentLevel)
                it[AchievementProgress.updatedAt] = Instant.now()
            }
        }
        if (changed == 0) return null
        Metrics.counter("achievement_claim_total", mapOf("code" to code))
        val rewards = ((claimed + 1)..currentLevel).mapNotNull { level ->
            definition.rewards.getOrNull(level)
        }
        return AchievementRewardDTO(code, rewards)
    }

    fun updateOnCatch(userId: Long, fishId: Long, locationId: Long): List<AchievementUnlock> {
        val fishDetails = inTxn {
            Fish.select { Fish.id eq fishId }.singleOrNull()?.let { row ->
                row[Fish.name] to row[Fish.rarity]
            }
        }
        val context = CatchContext(fishDetails?.first, fishDetails?.second, locationId)
        val unlocks = mutableListOf<AchievementUnlock>()
        definitions.forEach { definition ->
            if (!definition.isRelevantCatch(context)) return@forEach
            val rowId = ensureProgressRow(userId, definition)
            val previous = inTxn {
                AchievementProgress.select { AchievementProgress.id eq rowId }
                    .single()[AchievementProgress.level]
            }
            val progressValue = definition.progress(userId)
            val newLevel = levelIndex(definition.thresholds, progressValue)
            val uiLevel = minOf(newLevel, 4)
            if (newLevel > previous) {
                val changed = inTxn {
                    AchievementProgress.update({
                        (AchievementProgress.id eq rowId) and (AchievementProgress.level less newLevel)
                    }) {
                        it[AchievementProgress.level] = newLevel
                        it[AchievementProgress.updatedAt] = Instant.now()
                    }
                }
                if (changed == 0) return@forEach
                Metrics.counter("achievement_unlock_total", mapOf("code" to definition.code))
                unlocks.add(AchievementUnlock(definition.code, uiLevel))
            }
        }
        return unlocks
    }

    fun unlockMessages(unlocks: List<AchievementUnlock>, language: String): List<String> {
        if (unlocks.isEmpty()) return emptyList()
        val langIsRu = language.lowercase().startsWith("ru")
        return unlocks.mapNotNull { unlock ->
            val definition = definitionFor(unlock.code) ?: return@mapNotNull null
            val name = if (langIsRu) definition.nameRu else definition.nameEn
            val level = levelLabel(unlock.newLevelIndex, langIsRu)
            if (langIsRu) {
                "Открыто достижение «$name»: $level"
            } else {
                "Achievement unlocked: \"$name\" — $level"
            }
        }
    }

    private fun achievementListState(
        userId: Long,
        defs: List<AchievementDefinition>,
    ): AchievementListState = inTxn {
        val achievementIdsByCode = Achievements
            .slice(Achievements.id, Achievements.code)
            .select { Achievements.code inList defs.map { it.code } }
            .associate { row -> row[Achievements.code] to row[Achievements.id].value }
        val achievementIds = achievementIdsByCode.values.toList()
        var rowsByAchievementId = achievementProgressRows(userId, achievementIds)
        val missingAchievementIds = achievementIds.filter { it !in rowsByAchievementId }
        if (missingAchievementIds.isNotEmpty()) {
            val now = Instant.now()
            missingAchievementIds.forEach { achievementId ->
                AchievementProgress.insertIgnore { row ->
                    row[AchievementProgress.userId] = userId
                    row[AchievementProgress.achievementId] = achievementId
                    row[level] = 0
                    row[claimedLevel] = 0
                    row[updatedAt] = now
                }
            }
            rowsByAchievementId = achievementProgressRows(userId, achievementIds)
        }
        val rowsByCode = achievementIdsByCode.mapNotNull { (code, achievementId) ->
            rowsByAchievementId[achievementId]?.let { code to it }
        }.toMap()
        AchievementListState(
            progressByCode = achievementProgressValues(userId, defs),
            progressRowsByCode = rowsByCode,
        )
    }

    private fun achievementProgressRows(
        userId: Long,
        achievementIds: List<Long>,
    ): Map<Long, AchievementProgressSnapshot> {
        if (achievementIds.isEmpty()) return emptyMap()
        return AchievementProgress
            .select {
                (AchievementProgress.userId eq userId) and
                    (AchievementProgress.achievementId inList achievementIds)
            }
            .associate { row ->
                row[AchievementProgress.achievementId].value to AchievementProgressSnapshot(
                    rowId = row[AchievementProgress.id].value,
                    level = row[AchievementProgress.level],
                    claimedLevel = row[AchievementProgress.claimedLevel],
                )
            }
    }

    private fun achievementProgressValues(
        userId: Long,
        defs: List<AchievementDefinition>,
    ): Map<String, Double> {
        val result = mutableMapOf<String, Double>()

        val rarityCount = Catches.id.count()
        val rarityCounts = (Catches innerJoin Fish)
            .slice(Fish.rarity, rarityCount)
            .select { Catches.userId eq userId }
            .groupBy(Fish.rarity)
            .associate { row -> row[Fish.rarity] to row[rarityCount].toDouble() }
        result[SIMPLE_FISHER_CODE] = rarityCounts["common"] ?: 0.0
        result[UNCOMMON_FISHER_CODE] = rarityCounts["uncommon"] ?: 0.0
        result[RARE_FISHER_CODE] = rarityCounts["rare"] ?: 0.0
        result[EPIC_FISHER_CODE] = rarityCounts["epic"] ?: 0.0
        result[MYTHIC_FISHER_CODE] = rarityCounts["mythic"] ?: 0.0
        result[LEGENDARY_FISHER_CODE] = rarityCounts["legendary"] ?: 0.0

        val collected = (Catches innerJoin Fish)
            .slice(Fish.name)
            .select { (Catches.userId eq userId) and (Fish.name inList (koiFishNames + goldfishNames)) }
            .groupBy(Fish.name)
            .map { it[Fish.name] }
        result[KOI_COLLECTOR_CODE] = collected.count { it in koiFishNames }.toDouble()
        result[GOLDFISH_COLLECTOR_CODE] = collected.count { it in goldfishNames }.toDouble()

        val locationIdsByCode = defs.mapNotNull { def -> def.locationId?.let { def.code to it } }
        if (locationIdsByCode.isNotEmpty()) {
            val locationIds = locationIdsByCode.map { it.second }
            val uniqueFishByLocation = mutableMapOf<Long, MutableSet<Long>>()
            Catches
                .slice(Catches.locationId, Catches.fishId)
                .select { (Catches.userId eq userId) and (Catches.locationId inList locationIds) }
                .groupBy(Catches.locationId, Catches.fishId)
                .forEach { row ->
                    val locationId = row[Catches.locationId].value
                    uniqueFishByLocation.getOrPut(locationId) { mutableSetOf() }
                        .add(row[Catches.fishId].value)
                }
            locationIdsByCode.forEach { (code, locationId) ->
                result[code] = uniqueFishByLocation[locationId]?.size?.toDouble() ?: 0.0
            }
        }

        val totalWeight = Catches.weight.sum()
        val totalKg = Catches
            .slice(totalWeight)
            .select { Catches.userId eq userId }
            .singleOrNull()
            ?.get(totalWeight) ?: 0.0
        result[TRAVELER_CODE] = Locations
            .select { (Locations.unlockKg lessEq totalKg) and Locations.specialEventId.isNull() }
            .count()
            .toDouble()

        result[TROPHY_HUNTER_CODE] = heaviestCatchKg(userId)
        result[TOURNAMENT_WINNER_CODE] = UserPrizes.select { UserPrizes.userId eq userId }.count().toDouble()
        result[EVENT_LAUREATE_CODE] = SpecialEventPrizes
            .slice(SpecialEventPrizes.eventId)
            .select { SpecialEventPrizes.userId eq userId }
            .map { it[SpecialEventPrizes.eventId].value }
            .toSet()
            .size
            .toDouble()
        result[DAILY_RATING_STAR_CODE] = RatingPrizes.select { RatingPrizes.userId eq userId }.count().toDouble()
        return result
    }

    private fun uniqueFishCaughtAtLocation(userId: Long, locationId: Long): Double = inTxn {
        Catches
            .slice(Catches.fishId)
            .select { (Catches.userId eq userId) and (Catches.locationId eq locationId) }
            .groupBy(Catches.fishId)
            .count()
            .toDouble()
    }

    private fun roundForDisplay(code: String, value: Double): Double =
        if (code == TROPHY_HUNTER_CODE) {
            (value * 100).roundToInt() / 100.0
        } else {
            value
        }

    private fun formatAchievementValue(code: String, value: Double, langIsRu: Boolean): String {
        return if (code == TROPHY_HUNTER_CODE) {
            val rounded = roundForDisplay(code, value)
            val formatted = String.format(Locale.US, "%.2f", rounded)
            if (langIsRu) "$formatted кг" else "$formatted kg"
        } else {
            value.toInt().toString()
        }
    }

    private fun collectionCatchCount(userId: Long, names: Collection<String>): Double = inTxn {
        (Catches innerJoin Fish)
            .slice(Fish.name)
            .select { (Catches.userId eq userId) and (Fish.name inList names) }
            .groupBy(Fish.name)
            .count()
            .toDouble()
    }

    private fun rarityCatchCount(userId: Long, rarity: String): Double = inTxn {
        (Catches innerJoin Fish)
            .slice(Catches.id)
            .select { (Catches.userId eq userId) and (Fish.rarity eq rarity) }
            .count()
            .toDouble()
    }

    private fun unlockedLocationsCount(userId: Long): Double = inTxn {
        val totalKg = Catches.slice(Catches.weight.sum())
            .select { Catches.userId eq userId }
            .singleOrNull()?.get(Catches.weight.sum()) ?: 0.0
        Locations.select { (Locations.unlockKg lessEq totalKg) and Locations.specialEventId.isNull() }.count().toDouble()
    }

    private fun heaviestCatchKg(userId: Long): Double = inTxn {
        val row = Catches
            .slice(Catches.weight)
            .select { Catches.userId eq userId }
            .orderBy(Catches.weight, SortOrder.DESC)
            .limit(1)
            .singleOrNull()
        row?.get(Catches.weight) ?: 0.0
    }

    private fun commonCatchCount(userId: Long): Double = rarityCatchCount(userId, "common")
    private fun uncommonCatchCount(userId: Long): Double = rarityCatchCount(userId, "uncommon")
    private fun rareCatchCount(userId: Long): Double = rarityCatchCount(userId, "rare")
    private fun epicCatchCount(userId: Long): Double = rarityCatchCount(userId, "epic")
    private fun mythicCatchCount(userId: Long): Double = rarityCatchCount(userId, "mythic")
    private fun legendaryCatchCount(userId: Long): Double = rarityCatchCount(userId, "legendary")
    private fun tournamentPrizeCount(userId: Long): Double = inTxn {
        UserPrizes.select { UserPrizes.userId eq userId }.count().toDouble()
    }

    private fun eventPrizeEventCount(userId: Long): Double = inTxn {
        SpecialEventPrizes
            .slice(SpecialEventPrizes.eventId)
            .select { SpecialEventPrizes.userId eq userId }
            .map { it[SpecialEventPrizes.eventId].value }
            .toSet()
            .size
            .toDouble()
    }

    private fun dailyRatingPrizeCount(userId: Long): Double = inTxn {
        RatingPrizes.select { RatingPrizes.userId eq userId }.count().toDouble()
    }

    private fun levelLabel(index: Int, ru: Boolean): String =
        when {
            index >= 4 -> if (ru) "Платина" else "Platinum"
            index == 3 -> if (ru) "Золото" else "Gold"
            index == 2 -> if (ru) "Серебро" else "Silver"
            index == 1 -> if (ru) "Бронза" else "Bronze"
            else -> if (ru) "Нет уровня" else "No tier"
        }
}
