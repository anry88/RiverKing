package service

import db.*
import org.jetbrains.exposed.sql.*
import util.Rng
import kotlin.math.min
import kotlin.random.Random

/** A DB snapshot for a cast, a forecast, or a whole guide page. No player state or rolls are cached. */
internal class BaitResolver(locationIds: Collection<Long>, private val rules: Int = BaitCatalog.VERSION, allSpecies: Boolean = false) {
    data class Lure(val id: Long, val code: String, val basic: Boolean, val allowed: List<String>, val profile: ResultRow) {
        fun name(en: Boolean) = profile[if (en) BaitProfiles.nameEn else BaitProfiles.nameRu]
        fun hint(en: Boolean) = profile[if (en) BaitProfiles.hintEn else BaitProfiles.hintRu]
        fun guide(en: Boolean) = baitGuideDescription(code, en)
    }

    val lures = (BaitProfiles innerJoin Lures).selectAll().where { BaitProfiles.version eq rules }
        .orderBy(Lures.id).map {
            Lure(it[Lures.id].value, it[Lures.code]!!, it[Lures.kind] == "basic",
                it[BaitProfiles.rarities].split(','), it)
        }
    fun resolve(row: ResultRow): Lure {
        val key = row[Lures.code] ?: legacy.getValue(row[Lures.name])
        return lures.single { it.code == key }
    }

    val sites = Locations.selectAll().where { Locations.id inList locationIds }.associateBy { it[Locations.id].value }
    private val events = sites.values.mapNotNull { it[Locations.specialEventId] }
    private val regular = LocationFishWeights.selectAll().where { LocationFishWeights.locationId inList locationIds }
        .groupBy { it[LocationFishWeights.locationId].value }
    private val special = SpecialEventFish.selectAll().where { SpecialEventFish.eventId inList events }
        .groupBy { it[SpecialEventFish.eventId].value }
    val weights = sites.mapValues { (id, site) ->
        val event = site[Locations.specialEventId]
        if (event == null) regular[id].orEmpty().associate { it[LocationFishWeights.fishId].value to it[LocationFishWeights.weight] }
        else special[event].orEmpty().associate { it[SpecialEventFish.fishId].value to it[SpecialEventFish.weight] }
    }
    private val ids = if (allSpecies) FishDietProfiles.select(FishDietProfiles.fish)
        .where { FishDietProfiles.version eq rules }.map { it[FishDietProfiles.fish].value }.toSet()
    else weights.values.flatMap { it.keys }.toSet()
    val fish = (FishDietProfiles innerJoin Fish).selectAll().where {
        (FishDietProfiles.version eq rules) and (Fish.id inList ids)
    }.orderBy(Fish.id).associateBy { it[Fish.id].value }
    private val links = FishBaitPreferences.selectAll().where {
        (FishBaitPreferences.version eq rules) and (FishBaitPreferences.fish inList ids)
    }.associateBy { it[FishBaitPreferences.fish].value to it[FishBaitPreferences.lure].value }

    fun candidates(site: Long, bait: Lure): List<BaitCatalog.Candidate> =
        weights.getValue(site).mapNotNull { (id, weight) ->
            val row = fish.getValue(id)
            val rarity = row[Fish.rarity]
            if (rarity !in bait.allowed) return@mapNotNull null
            val link = links[id to bait.id]
            BaitCatalog.Candidate(id, rarity, weight, link?.get(FishBaitPreferences.role),
                link?.get(FishBaitPreferences.strength) ?: 0.0,
                row[FishDietProfiles.diet] == "koi" || row[FishDietProfiles.code].startsWith("goldfish_"))
        }.sortedBy { it.fishId }

    fun strength(fishId: Long, code: String) =
        links[fishId to lures.single { it.code == code }.id]?.get(FishBaitPreferences.strength) ?: 0.0

    fun preference(fishId: Long, bait: Lure) = links[fishId to bait.id]?.get(FishBaitPreferences.role)

    // The guide assigns a colour to the pair, independent of the wait rolled for one cast.
    private fun rates(site: Long, bait: Lure): List<Map<Long, Double>> {
        val rows = candidates(site, bait)
        val windows = (5..30).map { distribution(rows, bait.basic, it) }
        val mean = windows.map { it.values.sum() }.average()
        val recovery = recoveredMissShare(mean)
        if (recovery == 0.0) return windows
        return windows.map { chances ->
            val bite = chances.values.sum()
            if (bite == 0.0) chances else {
                // Preserve the species mix for this wait, including all rarity restrictions.
                val scale = 1.0 + (1.0 - bite) * recovery / bite
                chances.mapValues { it.value * scale }
            }
        }
    }

    fun forecast(site: Long, bait: Lure): Map<Long, Double> {
        val windows = rates(site, bait)
        val mean = mutableMapOf<Long, Double>()
        for (chances in windows) {
            for ((id, p) in chances) mean[id] = (mean[id] ?: 0.0) + p / windows.size
        }
        return mean.toList().sortedByDescending { it.second }.toMap()
    }

    fun draw(site: Long, bait: Lure, random: Random): BaitCastStore.Result {
        val wait = random.nextInt(5, 31)
        val probabilities = rates(site, bait)[wait - 5]
        // One draw on [0,1). Unassigned mass is NO_BITE, even on auto or a first cast.
        var roll = random.nextDouble()
        for ((id, p) in probabilities) {
            roll -= p
            if (roll < 0) {
                val row = fish.getValue(id)
                val weight = Rng.logNormalKg(row[Fish.meanKg], row[Fish.varKg]) * sites.getValue(site)[Locations.sizeMultiplier]
                return BaitCastStore.Bite(id, weight, wait)
            }
        }
        return BaitCastStore.NoBite
    }

    fun rodTarget(probabilities: Map<Long, Double>): Pair<String, Boolean>? =
        probabilities.entries.groupBy { (id, _) ->
            val f = fish.getValue(id)
            f[Fish.water] to f[Fish.predator]
        }.maxByOrNull { (_, entries) -> entries.sumOf { it.value } }?.key

    companion object {
        // No inventory rewrite here. Old grants use the agreed one-to-one mapping until RIV-39.
        val legacy = mapOf("Пресная мирная" to "sweet_corn", "Пресная хищная" to "earthworm",
            "Морская мирная" to "mussel_meat", "Морская хищная" to "cut_fish",
            "Пресная мирная+" to "fish_boilies", "Пресная хищная+" to "live_minnow",
            "Морская мирная+" to "scallop_meat", "Морская хищная+" to "squid_strips")
        // Only future grants are redirected. Existing stacks and active casts migrate separately.
        fun rewardName(name: String): String {
            if (!DB.baitFishingEnabled || name !in legacy) return name
            return requireNotNull(catalogBait(name)).ru.name
        }

        fun catalogBait(name: String): CatalogBait? {
            if (!DB.baitFishingEnabled) return null
            val code = legacy[name]
            return BaitCatalog.seed.baits.firstOrNull { it.code == code || it.ru.name == name }
        }

        private val upper = setOf("epic", "mythic", "legendary")
        private val common = setOf("common", "uncommon")

        fun quality(p: Double) = when {
            p <= 0.0 -> "none"
            p < 0.25 -> "weak"
            p < 0.65 -> "moderate"
            else -> "good"
        }

        fun recoveredMissShare(mean: Double): Double = when (quality(mean)) {
            "good" -> 0.57
            // Approach green without promoting yellow pairs into a misleading class.
            "moderate" -> min(0.05, (0.65 - mean) / 2) / (1.0 - mean)
            else -> 0.0
        }

        fun modifier(rarity: String, t: Double) = when (rarity) {
            "common" -> 1.0 - 0.7 * t
            "uncommon" -> 0.6 + 0.3 * t
            "rare" -> 0.39 + 0.52 * t
            "epic" -> 0.4 + 0.6 * t
            "mythic" -> 0.45 + 0.75 * t
            "legendary" -> 0.3 + 0.6 * t
            else -> 1.0
        }

        /** RIV-30 dynamic.encounter and revision.adjust, before hook/escape. */
        fun distribution(pool: List<BaitCatalog.Candidate>, basic: Boolean, wait: Int): Map<Long, Double> {
            require(wait in 5..30)
            val rows = if (basic) pool.filterNot { it.rarity in upper } else pool
            val weights = rows.associateWith { it.density * modifier(it.rarity, (wait - 5) / 25.0) }
            val total = weights.values.sum()
            if (total <= 0.0) return emptyMap()
            val base = weights.filterKeys { it.recommended || it.role == "incidental" }
                .mapValues { (f, w) -> w / total * f.strength }
            val fixed = base.filterKeys { it.rarity !in common }.toMutableMap()
            val interested = base.filterKeys { it.rarity in common && it.role != "incidental" }.toMutableMap()
            val incidental = base.filterKeys { it.rarity in common && it.role == "incidental" }.toMutableMap()
            val fade = if (fixed.keys.any { it.rarity in upper }) (1 - base.values.sum() / 0.30).coerceAtLeast(0.0) else 0.0
            for ((f, w) in weights) {
                if (f.role != "bycatch") continue
                if (f.rarity in common) interested[f] = w / total * f.strength
                else if (f.rarity == "rare" && fade > 0) fixed[f] = w / total * f.strength * fade
            }
            if (incidental.isEmpty()) {
                for ((f, w) in weights) if (f.rarity == "common" && f !in interested) incidental[f] = w / total * 0.08
            }
            val ceiling = if (basic) 0.79 else 0.90
            val half = if (basic) 0.016 else 0.030
            val s = interested.values.sum()
            val remaining = 1.0 - fixed.values.sum()
            val regular = ceiling * s / (s + half)
            val result = fixed.toMutableMap()
            for ((f, w) in interested) result[f] = remaining * ceiling * w / (s + half)
            for ((f, w) in incidental) result[f] = remaining * (1 - regular) * w

            // Move at most 30% of lower-tier mass to already reachable trophies.
            val donors = result.filterKeys { it.rarity in common }
            val available = donors.values.sum()
            if (available > 0 && !basic) {
                val bonus = fixed.filterKeys { it.rarity in upper }.mapValues { (f, p) ->
                    val (scale, saturation) = when {
                        f.collectible -> 0.010 to 0.0015
                        f.rarity == "epic" -> 0.032 to 0.002
                        f.rarity == "mythic" -> 0.025 to 0.0015
                        else -> 0.016 to 0.001
                    }
                    p * scale / (p / f.strength + saturation)
                }
                val requested = bonus.values.sum()
                if (requested > 0.0) {
                    val factor = min(1.0, 0.30 * available / requested)
                    for ((f, p) in bonus) result[f] = result.getValue(f) + p * factor
                    for ((f, p) in donors) result[f] = p * (1 - requested * factor / available)
                }
            }
            check(result.values.sum() <= 1.0 + 1e-12 && result.values.all { it >= 0.0 })
            return result.filterValues { it > 0 }.mapKeys { it.key.fishId }
        }
    }
}
