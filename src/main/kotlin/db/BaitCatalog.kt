package db

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import java.security.MessageDigest

@Serializable
internal data class CatalogText(val name: String, val hint: String, val guide: String)

@Serializable
internal data class CatalogRecipe(
    val output: Int, val coins: Int, val water: String, val units: Int, val group: String, val required: Int,
)

@Serializable
internal data class CatalogBait(
    val code: String, val tier: String, val family: String, val allowed: List<String>,
    val ru: CatalogText, val en: CatalogText, val recipe: CatalogRecipe? = null,
)

@Serializable
internal data class CatalogDiet(val ru: String, val en: String)

@Serializable
internal data class CatalogLink(val role: String, val strength: Double)

@Serializable
internal data class CatalogSpecies(
    val code: String, val seed: String, val rarity: String, val category: String, val diet: String,
    val links: Map<String, CatalogLink>,
)

@Serializable
internal data class CatalogPool(
    val seed: String, val event: Boolean, val tags: List<String>, val ru: String, val en: String,
)

internal data class Category(val water: String, val group: String, val size: String, val units: Int) {
    val code = "${water}_${group}_$size"
}

private val categories = listOf("fresh", "salt").flatMap { water ->
    listOf("peaceful", "predator").flatMap { group ->
        listOf("small", "medium", "large").mapIndexed { i, size -> Category(water, group, size, i + 1) }
    }
}.associateBy { it.code }

@Serializable
internal data class CatalogSeed(
    val version: Int, val baits: List<CatalogBait>, val diets: Map<String, CatalogDiet>,
    val species: List<CatalogSpecies>, val pools: List<CatalogPool>,
) {
    fun validate() {
        val basic = listOf("common", "uncommon", "rare")
        val crafted = basic + listOf("epic", "mythic", "legendary")
        val byCode = baits.associateBy { it.code }
        require(version == BaitCatalog.VERSION && byCode.size == baits.size)
        require(baits.count { it.tier == "basic" } == 4 && baits.count { it.tier == "crafted" } == 24)
        val codePattern = Regex("[a-z0-9_-]{1,64}")
        for (b in baits) {
            require(b.code.matches(codePattern) && b.family.isNotBlank())
            for (t in listOf(b.ru, b.en)) {
                require(t.name.isNotBlank() && t.name.length <= 100 && t.hint.isNotBlank() && t.guide.isNotBlank())
            }
            if (b.tier == "basic") {
                require(b.recipe == null && b.allowed == basic)
            } else {
                require(b.tier == "crafted" && b.allowed == crafted)
                val r = requireNotNull(b.recipe)
                require(r.coins > 0 && r.output > 0 && r.units > 3L * r.output)
                require(r.water in setOf("fresh", "salt") && r.group in setOf("any", "peaceful", "predator"))
                require(r.required in 0..r.units && (r.group == "any") == (r.required == 0))
            }
        }
        require(species.isNotEmpty() && species.distinctBy { it.code }.size == species.size)
        require(species.distinctBy { it.seed }.size == species.size)
        for (f in species) {
            val diet = diets.getValue(f.diet)
            require(f.code.matches(codePattern) && f.category in categories && f.rarity in crafted)
            require(diet.ru.isNotBlank() && diet.en.isNotBlank())
            require(f.links.values.count { it.role == "preferred" } == 2)
            require(f.links.values.count { it.role == "alternatives" } == 2)
            for ((code, link) in f.links) {
                val bait = byCode.getValue(code)
                require(link.role in setOf("preferred", "alternatives", "incidental", "bycatch", "locked"))
                if (link.role == "locked") {
                    require(f.rarity !in bait.allowed && link.strength == 0.0)
                } else {
                    require(f.rarity in bait.allowed && link.strength > 0 && link.strength <= 1.0)
                }
            }
        }
        require(pools.distinctBy { it.seed }.size == pools.size)
        require(pools.all { it.tags.isNotEmpty() && it.ru.isNotBlank() && it.en.isNotBlank() })
    }
}

/** Called inside DB.init's transaction. Existing rules are immutable, including the price of a batch. */
object BaitCatalog {
    const val VERSION = 1
    private val raw by lazy {
        checkNotNull(javaClass.getResourceAsStream("/bait-catalog-v$VERSION.json")).use { it.readBytes() }
    }
    internal val seed by lazy { Json.decodeFromString<CatalogSeed>(raw.decodeToString()).also { it.validate() } }
    private val tables = arrayOf(
        BaitRuleVersions, BaitProfiles, KeepnetCategories, KeepnetInventory, FishDietProfiles,
        FishBaitPreferences, LocationBiomes, BaitRecipes, BaitRecipeCategories, BaitCraftLog,
        BaitCraftInputs, BaitActiveCasts,
    )

    internal fun install() {
        SchemaUtils.create(*tables)
        val hash = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
        val installed = BaitRuleVersions.selectAll().where { BaitRuleVersions.version eq VERSION }.singleOrNull()
        if (installed != null) {
            check(installed[BaitRuleVersions.digest] == hash) { "Changed bait catalog requires a new rules version" }
        } else {
            BaitRuleVersions.insert {
                it[version] = VERSION
                it[digest] = hash
            }
            insertSeed()
        }
        val regular = Locations.selectAll().where { Locations.specialEventId.isNull() }.associate { it[Locations.name] to it[Locations.id].value }
        for (pool in seed.pools.filterNot { it.event }) {
            bindLocation(regular.getValue(pool.seed), pool)
        }
        Locations.selectAll().where { Locations.specialEventId.isNotNull() }.toList().forEach {
            bindEvent(it[Locations.id].value, it[Locations.name])
        }
        check(BaitProfiles.selectAll().where { BaitProfiles.version eq VERSION }.count() == seed.baits.size.toLong())
        check(BaitRecipeCategories.selectAll().where { BaitRecipeCategories.version eq VERSION }.count() ==
            seed.baits.count { it.recipe != null } * 6L)
        check(BaitRecipes.selectAll().where { BaitRecipes.version eq VERSION }.count() == seed.baits.count { it.recipe != null }.toLong())
        check(FishBaitPreferences.selectAll().where { FishBaitPreferences.version eq VERSION }.count() ==
            seed.species.sumOf { it.links.size.toLong() })
        val known = eligibleFishIds()
        check(known.size == seed.species.size)
        check(LocationFishWeights.selectAll().all { it[LocationFishWeights.fishId].value in known }) {
            "Regular pool contains a species missing from the bait catalog"
        }
    }

    private fun insertSeed() {
        val existing = KeepnetCategories.selectAll().associateBy { it[KeepnetCategories.code] }
        for (c in categories.values) {
            val old = existing[c.code]
            if (old == null) {
                KeepnetCategories.insert {
                    it[code] = c.code
                    it[water] = c.water
                    it[group] = c.group
                    it[size] = c.size
                    it[units] = c.units
                }
            } else {
                check(old[KeepnetCategories.units] == c.units && old[KeepnetCategories.water] == c.water &&
                    old[KeepnetCategories.group] == c.group && old[KeepnetCategories.size] == c.size)
            }
        }
        val ids = seed.baits.associate { b ->
            val old = Lures.selectAll().where { Lures.code eq b.code }.singleOrNull()
            val id = if (old != null) {
                check(old[Lures.kind] == b.tier)
                old[Lures.id]
            } else {
                Lures.insertAndGetId {
                    it[code] = b.code
                    it[kind] = b.tier
                    it[name] = b.ru.name
                    it[modsJson] = "{}"
                }
            }
            BaitProfiles.insert {
                it[version] = VERSION
                it[lure] = id
                it[family] = b.family
                it[rarities] = b.allowed.joinToString(",")
                it[nameRu] = b.ru.name
                it[nameEn] = b.en.name
                it[hintRu] = b.ru.hint
                it[hintEn] = b.en.hint
                it[guideRu] = b.ru.guide
                it[guideEn] = b.en.guide
            }
            b.recipe?.let { r ->
                BaitRecipes.insert {
                    it[version] = VERSION
                    it[output] = id
                    it[quantity] = r.output
                    it[coins] = r.coins
                    it[units] = r.units
                    it[minimum] = r.required
                }
                for (c in categories.values.filter { it.water == r.water }) {
                    BaitRecipeCategories.insert {
                        it[version] = VERSION
                        it[output] = id
                        it[category] = c.code
                        it[countsTowardMinimum] = c.group == r.group
                    }
                }
            }
            b.code to id
        }
        val rows = Fish.selectAll().groupBy { it[Fish.name] }
        val fishIds = seed.species.associate { f ->
            val row = rows.getValue(f.seed).single()
            check(row[Fish.rarity] == f.rarity && f.category.startsWith(row[Fish.water] + "_" +
                (if (row[Fish.predator]) "predator_" else "peaceful_"))) { "Fish seed drift: ${f.code}" }
            val diet = seed.diets.getValue(f.diet)
            FishDietProfiles.insert {
                it[version] = VERSION
                it[fish] = row[Fish.id]
                it[code] = f.code
                it[category] = f.category
                it[FishDietProfiles.diet] = f.diet
                it[dietRu] = diet.ru
                it[dietEn] = diet.en
            }
            f.code to row[Fish.id]
        }
        val links = seed.species.flatMap { f -> f.links.map { (code, link) -> Triple(f.code, code, link) } }
        FishBaitPreferences.batchInsert(links, shouldReturnGeneratedValues = false) { (fishCode, bait, link) ->
            this[FishBaitPreferences.version] = VERSION
            this[FishBaitPreferences.fish] = fishIds.getValue(fishCode)
            this[FishBaitPreferences.lure] = ids.getValue(bait)
            this[FishBaitPreferences.role] = link.role
            this[FishBaitPreferences.strength] = link.strength
        }
    }


    /** The guide and resolver share the same pool. A missing preference is still relevant to
     * the denominator or incidental catch. No final probability is stored in the catalog. */
    data class Candidate(
        val fishId: Long, val rarity: String, val density: Double, val role: String?, val strength: Double,
    ) {
        val recommended get() = role == "preferred" || role == "alternatives"
    }

    fun pool(locationId: Long, lureId: Long, rules: Int = VERSION): List<Candidate> {
        val profile = BaitProfiles.selectAll().where {
            (BaitProfiles.version eq rules) and (BaitProfiles.lure eq lureId)
        }.single()
        val allowed = profile[BaitProfiles.rarities].split(',')
        val event = Locations.selectAll().where { Locations.id eq locationId }.single()[Locations.specialEventId]
        val densities = if (event == null) {
            LocationFishWeights.selectAll().where { LocationFishWeights.locationId eq locationId }
                .associate { it[LocationFishWeights.fishId] to it[LocationFishWeights.weight] }
        } else {
            SpecialEventFish.selectAll().where { SpecialEventFish.eventId eq event }
                .associate { it[SpecialEventFish.fishId] to it[SpecialEventFish.weight] }
        }
        if (densities.isEmpty()) return emptyList()
        val preferences = FishBaitPreferences.selectAll().where {
            (FishBaitPreferences.version eq rules) and (FishBaitPreferences.lure eq lureId) and
                (FishBaitPreferences.fish inList densities.keys)
        }.associateBy { it[FishBaitPreferences.fish] }
        return Fish.selectAll().where { (Fish.id inList densities.keys) and (Fish.rarity inList allowed) }
            .orderBy(Fish.id).map { row ->
                val id = row[Fish.id]
                val link = preferences[id]
                Candidate(id.value, row[Fish.rarity], densities.getValue(id),
                    link?.get(FishBaitPreferences.role), link?.get(FishBaitPreferences.strength) ?: 0.0)
            }
    }

    fun eligibleFishIds(): Set<Long> =
        FishBaitPreferences.select(FishBaitPreferences.fish).where {
            (FishBaitPreferences.version eq VERSION) and (FishBaitPreferences.role eq "preferred")
        }.withDistinct().mapTo(mutableSetOf()) { it[FishBaitPreferences.fish].value }

    fun bindEvent(locationId: Long, name: String) {
        val pool = seed.pools.firstOrNull { it.event && it.seed == name }
            ?: CatalogPool(name, true, listOf("event"), "Событийный водоём", "Event waters")
        bindLocation(locationId, pool)
    }

    private fun bindLocation(id: Long, pool: CatalogPool) {
        val old = LocationBiomes.selectAll().where {
            (LocationBiomes.version eq VERSION) and (LocationBiomes.location eq id)
        }.singleOrNull()
        val tags = pool.tags.joinToString(",")
        if (old == null) {
            LocationBiomes.insert {
                it[version] = VERSION
                it[location] = id
                it[LocationBiomes.tags] = tags
                it[descriptionRu] = pool.ru
                it[descriptionEn] = pool.en
            }
        } else if (old[LocationBiomes.tags] != tags) {
            LocationBiomes.update({ (LocationBiomes.version eq VERSION) and (LocationBiomes.location eq id) }) {
                it[LocationBiomes.tags] = tags
                it[descriptionRu] = pool.ru
                it[descriptionEn] = pool.en
            }
        }
    }

    /**
     * Offline down migration for a pre-launch database. Stop all writers first and
     * run as the last operation inside a transaction before restoring the old binary.
     */
    internal fun rollbackBeforeLaunch() {
        val tx = org.jetbrains.exposed.sql.transactions.TransactionManager.current()
        check(BaitRuleVersions.selectAll().single()[BaitRuleVersions.version] == VERSION)
        for (table in listOf(KeepnetInventory, BaitCraftLog, BaitCraftInputs, BaitActiveCasts)) {
            check(table.selectAll().empty()) { "Cannot roll back non-empty ${table.tableName}" }
        }
        val ids = BaitProfiles.selectAll().map { it[BaitProfiles.lure] }
        check(ids.size == seed.baits.size)
        check(Lures.selectAll().where { Lures.id inList ids }.map { it[Lures.code] }.toSet() ==
            seed.baits.map { it.code }.toSet())
        check(InventoryLures.selectAll().where { InventoryLures.lureId inList ids }.empty())
        check(Users.selectAll().where { (Users.currentLureId inList ids) or (Users.castLureId inList ids) }.empty())
        check(PendingCatches.selectAll().where { PendingCatches.lureId inList ids }.empty())
        check(ReferralRewards.selectAll().where { ReferralRewards.lureId inList ids }.empty())
        for (table in tables.reversed()) tx.exec("DROP TABLE ${table.tableName}")
        Lures.deleteWhere { Lures.id inList ids }
        if (tx.db.url.startsWith("jdbc:sqlite:")) tx.exec("DROP INDEX IF EXISTS lures_catalog_code")
        tx.exec("ALTER TABLE Lures DROP COLUMN code")
        tx.exec("ALTER TABLE Lures DROP COLUMN kind")
    }
}
