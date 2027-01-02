package service

import db.*
import java.text.Collator
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import service.FishingService.*

/** One localized field guide for chat, web and Compose. Only the crafting service prices orders. */
internal class FishingBook(
    private val fishing: FishingService,
    private val crafting: CraftingService,
    private val eventImageUrl: (String?) -> String? = { null },
) {
    private val rodArt = mapOf("spark" to "yellow", "dew" to "green", "stream" to "blue", "abyss" to "black", "storm" to "silver")

    @Serializable
    data class Row(
        val label: String, val detail: String = "", val target: String? = null,
        val group: String = "", val image: String? = null, val lureId: Long? = null,
        val effectiveness: String? = null,
        val caughtHere: Boolean? = null,
        val locationImageUrl: String? = null,
        @Transient val eventWaters: List<String> = emptyList(),
    )

    @Serializable
    data class Filter(val group: String, val label: String)

    @Serializable
    data class Page(
        val title: String, val intro: String, val rows: List<Row>,
        val quote: CraftingService.Quote? = null,
        val filters: List<Filter> = emptyList(),
        @Transient val currentBait: String? = null,
    )

    fun page(uid: Long, key: String, batches: Int = 1): Page = transaction {
        val lang = fishing.userLanguage(uid)
        fun t(ru: String, en: String) = if (lang == "en") en else ru
        fun invalid(): Nothing = throw CraftingService.Rejected("invalid_request")
        if (batches < 1 || key.length > 64) invalid()
        val id = key.substringAfter('.')
        fun water(s: String) = if (s == "fresh") t("Пресная вода", "Freshwater") else t("Море", "Saltwater")
        fun type(s: String) = if (s == "predator") t("Хищная", "Predator") else t("Мирная", "Non-predator")
        fun fishWater(s: String) = if (s == "fresh") t("Пресноводная", "Freshwater") else t("Морская", "Saltwater")
        fun size(c: KeepnetService.Balance) = when (c.size) {
            "small" -> t("Мелкая", "Small")
            "medium" -> t("Средняя", "Medium")
            else -> t("Крупная", "Large")
        }
        fun family(c: KeepnetService.Balance) = "${fishWater(c.water)} · ${type(c.group)}"
        fun category(c: KeepnetService.Balance) = "${family(c)} · ${size(c)}"
        val balances by lazy { KeepnetService.inventoryTx(uid).categories.associateBy { it.category } }
        fun tier(s: String?) = if (s == "basic") t("Базовые", "Basic") else t("Крафтовые", "Crafted")
        fun rarity(s: String) = t(when (s) {
            "common" -> "Обычная"
            "uncommon" -> "Необычная"
            "rare" -> "Редкая"
            "epic" -> "Эпическая"
            "mythic" -> "Мифическая"
            "legendary" -> "Легендарная"
            else -> s
        }, s.replaceFirstChar { it.uppercase() })
        fun mark(f: BaitForecast) = when (f.effectiveness) {
            "good" -> "🟢"
            "moderate" -> "🟡"
            else -> "🔴"
        }
        fun lines(vararg parts: String?) = parts.filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
        val work = t("Мастерская", "Workshop")
        val keep = t("Садок", "Keepnet")
        val fish = t("Рыбы", "Fish")
        val waters = t("Водоёмы", "Waters")
        val baits = t("Приманки", "Baits")
        val units = t("ед.", "units")
        val guide by lazy { fishing.guide(lang, includeEvents = true, eventImageUrl = eventImageUrl) }
        val player by lazy { Users.selectAll().where { Users.id eq uid }.single() }
        val groups by lazy {
            FishDietProfiles.selectAll().where { FishDietProfiles.version eq BaitCatalog.VERSION }
                .associate { it[FishDietProfiles.fish].value to category(balances.getValue(it[FishDietProfiles.category])) }
        }
        fun species(f: GuideFishDTO, group: String = rarity(f.rarity)) =
            Row(f.name, listOfNotNull(rarity(f.rarity).takeUnless { it == group }, groups[f.id]).joinToString(" · "), "f.${f.id}", group)
        fun site(w: GuideLocationDTO, forecast: BaitForecast? = null) =
            Row(if (forecast == null) w.name else "${mark(forecast)} ${w.name}",
                target = "w.${w.id}", effectiveness = forecast?.effectiveness)
        fun bait(b: GuideLureDTO) = Row(b.name, target = "b.${b.code}", group = tier(b.kind), image = "baits/${b.code}")
        fun recipe(r: CraftingService.Recipe): Row {
            val q = r.batch
            return Row(r.name + " ×" + q.quantity, "${fishWater(q.water)} · ${q.units} $units · 🪙 ${q.coins}",
                "r.${q.lureId}", if (q.availableBatches > 0) t("Можно сделать", "Ready") else t("Не хватает ресурсов", "Need resources"),
                "baits/${r.code}")
        }
        val alphabet by lazy { Collator.getInstance(Locale.forLanguageTag(lang)).apply { strength = Collator.SECONDARY } }
        when {
            key == "keep" -> Page(keep, "", balances.values.map {
                Row("${size(it)} ${it.fishCount}", group = family(it), image = "keepnet/${it.category}")
            })
            key == "work" -> {
                val w = crafting.workshop(uid)
                Page(work, "🪙 ${w.coins}",
                    w.recipes.sortedBy { it.batch.availableBatches == 0 }.map(::recipe))
            }
            key.startsWith("r.") -> {
                val w = crafting.workshop(uid)
                val r = w.recipes.singleOrNull { it.batch.lureId == id.toLongOrNull() } ?: invalid()
                val q = if (batches == 1) r.batch else crafting.preview(uid, CraftingService.Request(w.version, r.batch.lureId, batches))
                val shortage = listOfNotNull(
                    if (q.missingUnits > 0) "${q.missingUnits} $units" else null,
                    if (q.missingGroupUnits > 0) "${type(q.group)} ≥ ${q.missingGroupUnits} $units" else null,
                    if (q.missingCoins > 0) "🪙 ${q.missingCoins}" else null,
                    if (q.missingCapacity > 0) t("Места", "Space") + " ${q.missingCapacity}" else null,
                ).joinToString(" · ")
                val rule = if (q.minimum > 0) t(", из них ", ", including ") +
                    "${type(q.group).lowercase()} ≥ ${q.minimum}" else ""
                val sources = w.categories.filter { it.water == q.water }
                val conversion = sources.distinctBy { it.size }.joinToString(" · ") { "${size(it)} = ${it.unitsPerCatch}" }
                Page(r.name + " ×" + q.quantity, lines(
                    "🪙 ${q.coins} / ${w.coins} · ${t("В запасе", "Owned")} ${q.owned}",
                    "${fishWater(q.water)} · ${q.units} $units$rule",
                    conversion,
                    shortage.takeIf { it.isNotEmpty() }?.let { t("Не хватает", "Short") + " — $it" },
                ), sources.mapNotNull { c ->
                    val debit = q.inputs[c.category] ?: 0L
                    if (debit == 0L) return@mapNotNull null
                    val used = c.fishUsed(debit)
                    val fromChange = minOf(c.remainder, debit)
                    val saved = used * c.unitsPerCatch - (debit - fromChange)
                    val count = if (used == 0L) "" else " −$used " + t("шт.", "fish")
                    val detail = lines(
                        if (fromChange > 0) t("Из остатков", "From leftovers") + " — $fromChange $units" else null,
                        if (saved > 0) t("Останется для следующего крафта", "Saved for next craft") + " — $saved $units" else null,
                    )
                    Row("${type(c.group)} · ${size(c)}$count", detail, image = "keepnet/${c.category}")
                }, quote = q)
            }
            // Old clients still request this page above the fishing scene.
            key == "tip" -> Page("", "", emptyList())
            key == "pick" -> {
                val stock = fishing.listLures(uid).filter { it.qty > 0 }.map { it.localized(lang) }.groupBy { it.code }
                val current = player[Users.currentLureId]?.value
                val locations = fishing.locations(uid, lang)
                val location = locations.firstOrNull { it.id == player[Users.currentLocationId]?.value }
                    ?: locations.first { !it.isEvent }
                val local = BaitGuide(mapOf(location.id to location.name), lang == "en").location(location.id)
                Page(baits, "", local.baitForecasts.flatMap { f ->
                    stock[f.code].orEmpty().map { item ->
                        val selected = if (item.id == current) " ✓" else ""
                        Row("${mark(f)} ${f.name} ×${item.qty}$selected", image = "baits/${f.code}", lureId = item.id, effectiveness = f.effectiveness)
                    }
                }, currentBait = stock.values.flatten().firstOrNull { it.id == current }?.displayName)
            }
            key == "fish" -> {
                val events = guide.locations.filter { it.isEvent }.associate { it.id to it.name }
                val rows = guide.fish.sortedWith(compareBy(alphabet) { it.name }).map { entry ->
                    species(entry).copy(eventWaters = entry.locationIds.mapNotNull(events::get))
                }
                val filters = listOf(
                    Filter(rarity("common"), t("Обычные", "Common")),
                    Filter(rarity("uncommon"), t("Необычные", "Uncommon")),
                    Filter(rarity("rare"), t("Редкие", "Rare")),
                    Filter(rarity("epic"), t("Эпические", "Epic")),
                    Filter(rarity("mythic"), t("Мифические", "Mythic")),
                    Filter(rarity("legendary"), t("Легендарные", "Legendary")),
                )
                Page(fish, "", rows, filters = filters)
            }
            key == "waters" -> {
                val current = t("Текущие", "Current")
                val past = t("Архив событий", "Past events")
                val rows = guide.locations.map { location ->
                    val archived = location.isPastEvent == true
                    site(location).copy(
                        locationImageUrl = location.imageUrl,
                        group = if (archived) past else current,
                        detail = if (location.isEvent && !archived) t("Событие", "Event") else "",
                    )
                }
                Page(waters, "", rows, filters = listOf(Filter(current, current), Filter(past, past)))
            }
            key == "baits" -> Page(baits, "", guide.lures.map(::bait))
            key == "rods" -> Page(t("Удочки", "Rods"), "", guide.rods.map { rod ->
                val specs = listOfNotNull("${rod.unlockKg} ${t("кг", "kg")}", rod.bonusWater?.let(::water),
                    rod.bonusPredator?.let { type(if (it) "predator" else "peaceful") }).joinToString(" · ")
                val bonus = if (rod.bonusWater != null || rod.bonusPredator != null)
                    t("Вдвое снижает базовый шанс сорваться", "Halves the base chance of escape") else null
                Row(rod.name, listOfNotNull(specs, bonus).joinToString("\n"), image = "rods/${rodArt[rod.code] ?: "yellow"}_rod")
            })
            key.startsWith("f.") -> {
                val f = guide.fish.singleOrNull { it.id == id.toLongOrNull() } ?: invalid()
                val best = t("Лучшие приманки", "Best baits")
                val favorites = f.preferences.filter { it.allowed && it.role == "preferred" }
                Page(f.name, lines(rarity(f.rarity), groups[f.id], f.diet),
                    favorites.map { Row(it.name, target = "b.${it.code}", group = best, image = "baits/${it.code}") } +
                        guide.locations.filter { it.id in f.locationIds }.map { site(it).copy(group = waters) })
            }
            key.startsWith("w.") -> {
                val siteId = id.removeSuffix(".fish").toLongOrNull() ?: invalid()
                val w = guide.locations.singleOrNull { it.id == siteId } ?: invalid()
                val rows = if (id.endsWith(".fish")) {
                    val caughtHere = Catches.select(Catches.fishId).where {
                        (Catches.userId eq uid) and (Catches.locationId eq siteId)
                    }.withDistinct().mapTo(mutableSetOf()) { it[Catches.fishId].value }
                    val rarityOrder = listOf("common", "uncommon", "rare", "epic", "mythic", "legendary")
                    guide.fish.filter { siteId in it.locationIds }
                        .sortedWith(compareBy<GuideFishDTO> { rarityOrder.indexOf(it.rarity) }.thenBy(alphabet) { it.name })
                        .map { species(it).copy(caughtHere = it.id in caughtHere) }
                } else w.baitForecasts.map {
                    Row("${mark(it)} ${it.name}", target = "b.${it.code}", image = "baits/${it.code}", effectiveness = it.effectiveness)
                }
                Page(w.name, "", rows)
            }
            key.startsWith("b.") -> {
                val code = id.substringBefore('.')
                val b = guide.lures.singleOrNull { it.code == code } ?: invalid()
                val forecasts = guide.locations.map { site ->
                    site to site.baitForecasts.single { it.code == code }
                }
                val reachable = forecasts.flatMap { it.second.catchableFishIds }.toSet()
                val rarities = guide.fish.filter { it.id in reachable }.map { it.rarity }.toSet()
                val tiers = b.allowedRarities.filter { it in rarities }.joinToString(", ") { rarity(it).lowercase() }
                Page(b.name, lines(b.description,
                    tiers.takeIf { it.isNotBlank() }?.let { t("Редкость улова", "Catch rarity") + " — $it." }),
                    forecasts.map { (location, forecast) -> site(location, forecast) })
            }
            else -> invalid()
        }
    }
}
