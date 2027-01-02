package service

import db.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import service.FishingService.*

@Serializable
data class BaitForecast(
    val code: String,
    val name: String,
    val effectiveness: String,
    val catchableFishIds: List<Long>,
    val recommendedFishIds: List<Long>,
    val advice: String? = null,
    val recommendedRodCode: String? = null,
)

@Serializable
data class FoodPreference(val code: String, val name: String, val role: String, val allowed: Boolean)

internal class BaitGuide(private val sites: Map<Long, String>, private val en: Boolean, allSpecies: Boolean = false) {
    private val resolver = BaitResolver(sites.keys, allSpecies = allSpecies)
    private val lures = resolver.lures
    private val biomes = LocationBiomes.selectAll().where { LocationBiomes.version eq BaitCatalog.VERSION }
        .associate { it[LocationBiomes.location].value to it[if (en) LocationBiomes.descriptionEn else LocationBiomes.descriptionRu] }
    private val rods = Rods.selectAll().associate { (it[Rods.bonusWater] to it[Rods.bonusPredator]) to it[Rods.code] }
    private val lang = if (en) "en" else "ru"
    // Historical events can predate bait profiles. Keep their species in the book without inventing bait advice.
    private val missingProfiles = resolver.sites.filterValues { it[Locations.specialEventId] != null }.keys
        .flatMap { resolver.weights.getValue(it).keys }.toSet() - resolver.fish.keys
    private val brief = buildMap<Long, FishBriefDTO> {
        fun addFish(row: ResultRow) {
            put(row[Fish.id].value, FishBriefDTO(I18n.fish(row[Fish.name], lang), row[Fish.rarity]))
        }
        resolver.fish.values.forEach(::addFish)
        if (missingProfiles.isNotEmpty()) Fish.selectAll().where { Fish.id inList missingProfiles }.forEach(::addFish)
    }
    private val forecasts = sites.mapValues { (site, _) ->
        val incomplete = resolver.weights.getValue(site).keys.any { it in missingProfiles }
        val ranked = lures.map { it to if (incomplete) emptyMap() else resolver.forecast(site, it) }
            .sortedByDescending { it.second.values.sum() }
        val best = ranked.firstOrNull { it.second.values.sum() >= 0.25 }?.first?.name(en)
        ranked.map { (bait, values) ->
            val quality = BaitResolver.quality(values.values.sum())
            val advice = if (quality != "weak" && quality != "none") null
                else if (best != null) {
                    if (en) "Bites are unlikely. Try $best here." else "Можно остаться без поклёвки. Здесь лучше попробовать «$best»."
                } else if (en) "Try another fishing spot." else "Попробуйте другой водоём."
            BaitForecast(bait.code, bait.name(en), quality, values.keys.toList(),
                values.keys.filter { resolver.preference(it, bait) in listOf("preferred", "alternatives") },
                advice, resolver.rodTarget(values)?.let { rods[it] })
        }
    }

    fun location(id: Long): GuideLocationDTO {
        val ranking = forecasts.getValue(id)
        return GuideLocationDTO(id, sites.getValue(id), resolver.weights.getValue(id).keys.map { brief.getValue(it) },
            ranking.filter { it.recommendedFishIds.isNotEmpty() }.map { it.name },
            isEvent = resolver.sites.getValue(id)[Locations.specialEventId] != null, biome = biomes[id], baitForecasts = ranking)
    }

    fun build(rodDtos: List<GuideRodDTO>): GuideDTO {
        val fishDtos = brief.map { (id, species) ->
            val locations = sites.filterKeys { id in resolver.weights.getValue(it) }
            val row = resolver.fish[id] ?: return@map GuideFishDTO(id, species.name, species.rarity,
                locations.keys.toList(), locations.values.toList(), emptyList())
            val links = lures.mapNotNull { lure ->
                val role = resolver.preference(id, lure) ?: return@mapNotNull null
                FoodPreference(lure.code, lure.name(en), role, row[Fish.rarity] in lure.allowed)
            }.sortedByDescending { resolver.strength(id, it.code) }
            val names = links.filter { it.allowed && it.role in listOf("preferred", "alternatives") }.map { it.name }
            GuideFishDTO(id, species.name, species.rarity, locations.keys.toList(),
                locations.values.toList(), names, links, row[if (en) FishDietProfiles.dietEn else FishDietProfiles.dietRu])
        }
        val lureDtos = lures.map { lure ->
            val places = forecasts.filterValues { list -> list.any { it.code == lure.code && it.recommendedFishIds.isNotEmpty() } }
            val targets = resolver.fish.keys.filter { resolver.fish.getValue(it)[Fish.rarity] in lure.allowed && resolver.preference(it, lure) in listOf("preferred", "alternatives") }
                .sortedByDescending { resolver.strength(it, lure.code) }.map { brief.getValue(it) }
            GuideLureDTO(lure.name(en), targets, places.keys.map { sites.getValue(it) }, lure.code,
                if (lure.basic) "basic" else "crafted", lure.allowed, lure.hint(en), lure.guide(en))
        }
        return GuideDTO(sites.keys.map { location(it) }, fishDtos, lureDtos, rodDtos)
    }
}
