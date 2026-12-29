package service

import db.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import service.FishingService.*

/** One localized field guide for chat, web and Compose. Only the crafting service prices orders. */
internal class FishingBook(private val fishing: FishingService, private val crafting: CraftingService) {
    private val rodArt = mapOf("spark" to "yellow", "dew" to "green", "stream" to "blue", "abyss" to "black", "storm" to "silver")

    @Serializable
    data class Row(
        val label: String, val detail: String = "", val target: String? = null,
        val group: String = "", val image: String? = null, val lureId: Long? = null,
        val effectiveness: String? = null,
    )

    @Serializable
    data class Page(
        val title: String, val intro: String, val rows: List<Row>,
        val quote: CraftingService.Quote? = null,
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
        fun role(p: FoodPreference) = when {
            !p.allowed -> t("Не подходит по редкости", "Outside the rarity range")
            p.role == "preferred" -> t("Любимая пища", "Preferred")
            p.role == "alternatives" -> t("Альтернативы", "Alternatives")
            else -> t("Случайный улов", "Occasional catch")
        }
        fun lines(vararg parts: String?) = parts.filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
        val work = t("Мастерская", "Workshop")
        val keep = t("Садок", "Keepnet")
        val fish = t("Рыбы", "Fish")
        val waters = t("Водоёмы", "Waters")
        val baits = t("Приманки", "Baits")
        val units = t("ед.", "units")
        val guide by lazy { fishing.guide(lang, includeEvents = true) }
        val player by lazy { Users.selectAll().where { Users.id eq uid }.single() }
        val here by lazy { guide.locations.firstOrNull { it.id == player[Users.currentLocationId]?.value } ?: guide.locations.first() }
        val groups by lazy {
            FishDietProfiles.selectAll().where { FishDietProfiles.version eq BaitCatalog.VERSION }
                .associate { it[FishDietProfiles.fish].value to category(balances.getValue(it[FishDietProfiles.category])) }
        }
        fun species(f: GuideFishDTO, group: String = rarity(f.rarity)) =
            Row(f.name, listOfNotNull(rarity(f.rarity).takeUnless { it == group }, groups[f.id]).joinToString(" · "), "f.${f.id}", group)
        fun site(w: GuideLocationDTO, forecast: BaitForecast? = null) =
            Row(if (forecast == null) w.name else "${mark(forecast)} ${w.name}",
                target = "w.${w.id}", effectiveness = forecast?.effectiveness)
        fun bait(b: GuideLureDTO) = Row(b.name, b.hint.orEmpty(), "b.${b.code}", tier(b.kind), "baits/${b.code}")
        fun recipe(r: CraftingService.Recipe): Row {
            val q = r.batch
            return Row(r.name + " ×" + q.quantity, "${fishWater(q.water)} · ${q.units} $units · 🪙 ${q.coins}",
                "r.${q.lureId}", if (q.availableBatches > 0) t("Можно сделать", "Ready") else t("Не хватает ресурсов", "Need resources"),
                "baits/${r.code}")
        }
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
                    val used = c.fishUsed(debit)
                    val change = (c.units - debit) % c.unitsPerCatch
                    if (used == 0L && c.remainder == 0L) return@mapNotNull null
                    val count = if (used == 0L) "" else " −$used " + t("шт.", "fish")
                    val leftover = if (change == 0L && c.remainder == 0L) "" else
                        t("Остаток сырья", "Leftover") + " ${c.remainder} → $change $units"
                    Row("${type(c.group)} · ${size(c)}$count", leftover, image = "keepnet/${c.category}")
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
                        Row("${mark(f)} ${f.name} ×${item.qty}$selected", lureId = item.id, effectiveness = f.effectiveness)
                    }
                })
            }
            key == "fish" -> Page(fish, "", guide.fish.sortedBy { it.name }.map { species(it) })
            key == "waters" -> Page(waters, "", guide.locations.map { site(it) })
            key == "baits" -> Page(baits, "", guide.lures.map(::bait))
            key == "rods" -> Page(t("Удочки", "Rods"), "", guide.rods.map {
                Row(it.name, listOfNotNull("${it.unlockKg} ${t("кг", "kg")}", it.bonusWater?.let(::water),
                    it.bonusPredator?.let { pred -> type(if (pred) "predator" else "peaceful") }).joinToString(" · "), image = "rods/${rodArt[it.code] ?: "yellow"}_rod")
            })
            key.startsWith("f.") -> {
                val f = guide.fish.singleOrNull { it.id == id.toLongOrNull() } ?: invalid()
                Page(f.name, lines(rarity(f.rarity), groups[f.id], f.diet,
                    if (f.rarity in listOf("epic", "mythic", "legendary")) t("Нужна крафтовая приманка.", "Requires crafted bait.") else null),
                    f.preferences.map { Row(it.name, tier(guide.lures.first { b -> b.code == it.code }.kind),
                        "b.${it.code}", role(it), "baits/${it.code}") } +
                        guide.locations.filter { it.id in f.locationIds }.map { site(it) })
            }
            key.startsWith("w.") -> {
                val w = guide.locations.singleOrNull { it.id == id.toLongOrNull() } ?: invalid()
                Page(w.name, "", w.baitForecasts.map {
                    Row("${mark(it)} ${it.name}", target = "b.${it.code}.${w.id}", effectiveness = it.effectiveness)
                })
            }
            key.startsWith("b.") -> {
                val code = id.substringBefore('.')
                val b = guide.lures.singleOrNull { it.code == code } ?: invalid()
                val w = if ('.' in id) guide.locations.singleOrNull { it.id == id.substringAfter('.').toLongOrNull() } ?: invalid() else here
                val local = w.baitForecasts.single { it.code == code }
                val possible = t("Возможный улов", "Possible catch")
                Page(b.name, lines(tier(b.kind), b.description, b.allowedRarities.joinToString(" · ", transform = ::rarity),
                    "${mark(local)} ${w.name}"),
                    buildList {
                        guide.fish.filter { it.id in local.catchableFishIds }.forEach { add(species(it, "$possible · ${w.name}")) }
                        for (f in guide.fish.filterNot { it.id in local.catchableFishIds }.sortedByDescending { it.rarity in listOf("epic", "mythic", "legendary") }) {
                            val p = f.preferences.firstOrNull { it.code == code && it.allowed && it.role in listOf("preferred", "alternatives") }
                            if (p != null) add(species(f, role(p)))
                        }
                        guide.locations.filterNot { it.id == w.id }.map { loc -> site(loc, loc.baitForecasts.single { it.code == code }) }
                            .sortedBy { listOf("good", "moderate", "weak", "none").indexOf(it.effectiveness) }.forEach(::add)
                    })
            }
            else -> invalid()
        }
    }
}
