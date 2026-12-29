package service

import db.BaitCatalog

/** Fixed contents by estimated demand (RIV-30). See docs/bait-crafting/rewards.md. */
internal object CraftedPacks {
    private val fresh = listOf(
        "live_minnow", "leech", "halibut_pellets", "krill_boilies",
        "crayfish", "fish_boilies", "amphipod", "spirulina_pellets",
        "caddisfly_larva", "maggot", "fermented_fish_bait", "fishmeal_dough",
    )
    private val salt = listOf(
        "sardine", "krill", "crab_meat", "octopus_tentacles",
        "scallop_meat", "herring_chunks", "squid_strips", "ballyhoo",
        "marine_shrimp", "eel_strips", "mackerel_chunks", "ragworm",
    )
    private val sizes = mapOf(
        "s" to listOf(3, 2, 2, 2, 1),
        "m" to listOf(5, 4, 4, 4, 3, 2, 2, 1),
        "l" to listOf(12, 8, 8, 8, 4, 4, 4, 4, 4, 2, 1, 1),
    )

    private val assortments = buildMap {
        for ((size, counts) in sizes) {
            put("fresh_boost_$size", fresh.zip(counts))
            put("salt_boost_$size", salt.zip(counts))
        }
        put("bundle_starter", fresh.zip(listOf(3, 2)))
        put("bundle_pro", fresh.zip(listOf(6, 4, 3, 2)) + salt.zip(listOf(3, 2)))
        put("bundle_whale", fresh.zip(listOf(16, 12, 8, 4)) + salt.zip(listOf(8, 4, 4, 4)))
    }
    private val baits = BaitCatalog.seed.baits.associateBy { it.code }

    fun contents(pack: FishingService.ShopPackage): List<Pair<String, Int>> {
        val original = pack.items.map { (name, qty) -> BaitResolver.rewardName(name) to qty }
        val mix = assortments[pack.id] ?: return original
        val basic = original.filter { (name, _) -> BaitResolver.catalogBait(name)?.tier == "basic" }
        return basic + mix.map { (code, qty) -> baits.getValue(code).ru.name to qty }
    }
}
