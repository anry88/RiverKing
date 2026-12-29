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
        val quote: CraftingService.Quote? = null, val autoCrafted: Boolean? = null,
    )

    fun setAuto(uid: Long, enabled: Boolean) = transaction {
        Users.update({ Users.id eq uid }) { it[autoUseCrafted] = enabled }
        enabled
    }

    fun page(uid: Long, key: String, batches: Int = 1): Page = transaction {
        val lang = fishing.userLanguage(uid)
        fun t(ru: String, en: String) = if (lang == "en") en else ru
        fun invalid(): Nothing = throw CraftingService.Rejected("invalid_request")
        if (batches < 1 || key.length > 64) invalid()
        val id = key.substringAfter('.')
        fun water(s: String) = if (s == "fresh") t("Пресная вода", "Freshwater") else t("Море", "Saltwater")
        fun type(s: String) = if (s == "predator") t("Хищная", "Predator") else t("Мирная", "Non-predator")
        fun category(c: KeepnetService.Balance) = listOf(water(c.water), type(c.group), when (c.size) {
            "small" -> t("Мелкая", "Small")
            "medium" -> t("Средняя", "Medium")
            else -> t("Крупная", "Large")
        }).joinToString(" · ")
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
        fun rating(f: BaitForecast) = when (f.effectiveness) {
            "good" -> t("Отлично", "Excellent")
            "moderate" -> t("Хорошо", "Good")
            "weak" -> t("Слабо", "Weak")
            else -> t("Крайне неэффективно", "Very ineffective")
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
        val coins = t("Монеты", "Coins")
        val units = t("Единицы рыбы", "Fish units")
        val frequency = t("Частота поклёвок", "Bite frequency")
        val event = t("События", "Events")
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
            Row(w.name, w.biome.orEmpty(), "w.${w.id}", forecast?.let(::rating) ?: if (w.isEvent) event else waters,
                effectiveness = forecast?.effectiveness)
        fun bait(b: GuideLureDTO) = Row(b.name, b.hint.orEmpty(), "b.${b.code}", tier(b.kind), "baits/${b.code}")
        fun recipe(r: CraftingService.Recipe): Row {
            val q = r.batch
            return Row(r.name + " ×" + q.quantity, lines("${water(q.water)} · $units ${q.units} · $coins ${q.coins}", r.hint),
                "r.${q.lureId}", if (q.availableBatches > 0) t("Можно сделать", "Ready") else t("Не хватает ресурсов", "Need resources"),
                "baits/${r.code}")
        }
        when {
            key == "keep" -> Page(keep, t("Каждый улов добавляет сырьё для мастерской.", "Each catch adds supplies for the workshop."),
                balances.values.map { Row(category(it) + " ×" + it.units, t("За улов", "Per catch") + " +${it.unitsPerCatch}",
                    group = water(it.water), image = "keepnet/${it.category}") })
            key == "work" -> {
                val w = crafting.workshop(uid)
                Page(work, "$coins ${w.coins} · " + t("Для рецептов нужны рыба и монеты.", "Recipes use fish and coins."),
                    w.recipes.sortedBy { it.batch.availableBatches == 0 }.map(::recipe))
            }
            key.startsWith("r.") -> {
                val w = crafting.workshop(uid)
                val r = w.recipes.singleOrNull { it.batch.lureId == id.toLongOrNull() } ?: invalid()
                val q = if (batches == 1) r.batch else crafting.preview(uid, CraftingService.Request(w.version, r.batch.lureId, batches))
                val shortage = listOf(units to q.missingUnits, type(q.group) to q.missingGroupUnits,
                    coins to q.missingCoins, t("Свободное место", "Free space") to q.missingCapacity)
                    .filter { it.second > 0 }.joinToString(" · ") { "${it.first} ${it.second}" }
                Page(r.name + " ×" + q.quantity, lines(
                    "$coins ${q.coins} / ${w.coins} · ${t("В запасе", "Owned")} ${q.owned}",
                    "${water(q.water)} · $units ${q.units}",
                    if (q.minimum > 0) t("Из них минимум", "Including at least") + " ${q.minimum} · ${type(q.group)}" else null,
                    shortage.takeIf { it.isNotEmpty() }?.let { t("Не хватает", "Short") + " — $it" },
                ), buildList {
                    add(Row(r.name, r.hint, "b.${r.code}", baits, "baits/${r.code}"))
                    for (c in w.categories.filter { it.water == q.water }) {
                        add(Row(category(c), t("В садке", "In keepnet") + " ${c.units} · " +
                            t("Расход", "Used") + " ${q.inputs[c.category] ?: 0}", "keep", keep, "keepnet/${c.category}"))
                    }
                    r.targets.forEach { add(Row(it.name, rarity(it.rarity), "f.${it.fishId}", fish)) }
                }, quote = q)
            }
            key == "tip" -> {
                val location = player[Users.currentLocationId]?.value ?: Locations.selectAll()
                    .where { Locations.specialEventId.isNull() }.orderBy(Locations.unlockKg).firstOrNull()?.get(Locations.id)?.value
                val lure = player[Users.currentLureId]?.value
                val f = if (location == null || lure == null) null else try {
                    fishing.forecast(uid, location, lure, lang)
                } catch (_: IllegalArgumentException) { null }
                Page(frequency, f?.let { lines("${it.name} · ${rating(it)}", it.advice) }.orEmpty(), emptyList())
            }
            key == "pick" -> {
                val stock = fishing.listLures(uid).filter { it.qty > 0 }.map { it.localized(lang) }.groupBy { it.code }
                val current = player[Users.currentLureId]?.value
                val selected = here.baitForecasts.firstOrNull { f -> stock[f.code]?.any { it.id == current } == true }
                val advice = selected?.let { lines("${it.name} · $frequency — ${rating(it)}", it.advice) }.orEmpty()
                Page(here.name, lines(advice, t("Можно выбрать любую приманку. Откройте карточку, чтобы узнать, кто здесь клюёт.",
                    "Use any bait. Open its card to see what you could catch here."),
                    t("При автоловле выбранная приманка расходуется первой, затем базовые. Разрешить брать другие крафтовые, когда базовые кончатся?",
                        "Auto fishing uses your selection first, then basic baits. Use other crafted baits when basics run out?")),
                    here.baitForecasts.flatMap { f -> stock[f.code].orEmpty().map { item ->
                        Row((if (item.id == current) "✓ " else "") + f.name + " ×" + item.qty,
                            lines("$frequency — ${rating(f)}", f.advice), "b.${f.code}", tier(item.kind), "baits/${f.code}", item.id, f.effectiveness)
                    } }, autoCrafted = player[Users.autoUseCrafted])
            }
            key == "fish" -> Page(fish, "", guide.fish.sortedBy { it.name }.map { species(it) })
            key == "waters" -> Page(waters, "", guide.locations.map { site(it) })
            key == "baits" -> Page(baits, t("Даже любимая еда рыбы не гарантирует улов.", "Even a favourite food is no guarantee of a catch."), guide.lures.map(::bait))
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
                Page(w.name, lines(if (w.isEvent) event else null, w.biome, t("По частоте поклёвок, от лучших приманок к худшим.",
                    "Baits ranked by bite frequency, best first.")), w.baitForecasts.map {
                    Row(it.name, lines("$frequency — ${rating(it)}", it.advice), "b.${it.code}.${w.id}",
                        baits, "baits/${it.code}", effectiveness = it.effectiveness)
                } + guide.fish.filter { w.id in it.locationIds }.map { species(it, fish) })
            }
            key.startsWith("b.") -> {
                val code = id.substringBefore('.')
                val b = guide.lures.singleOrNull { it.code == code } ?: invalid()
                val w = if ('.' in id) guide.locations.singleOrNull { it.id == id.substringAfter('.').toLongOrNull() } ?: invalid() else here
                val local = w.baitForecasts.single { it.code == code }
                val possible = t("Возможный улов", "Possible catch")
                Page(b.name, lines(tier(b.kind), b.hint, b.description, b.allowedRarities.joinToString(" · ", transform = ::rarity),
                    "${w.name} · $frequency — ${rating(local)}", local.advice,
                    if (local.catchableFishIds.isEmpty()) t("Здесь на эту приманку никто не ловится.", "No fish here take this bait.") else null),
                    buildList {
                        if (b.kind == "crafted") add(recipe(crafting.workshop(uid).recipes.single { it.code == code })
                            .copy(label = t("Открыть рецепт", "Open recipe")))
                        guide.fish.filter { it.id in local.catchableFishIds }.forEach { add(species(it, "$possible · ${w.name}")) }
                        for (f in guide.fish.sortedByDescending { it.rarity in listOf("epic", "mythic", "legendary") }) {
                            val p = f.preferences.firstOrNull { it.code == code && it.allowed && it.role in listOf("preferred", "alternatives") }
                            if (p != null) add(species(f, role(p)))
                        }
                        guide.locations.map { loc -> site(loc, loc.baitForecasts.single { it.code == code }) }
                            .sortedBy { listOf("good", "moderate", "weak", "none").indexOf(it.effectiveness) }.forEach(::add)
                    })
            }
            else -> invalid()
        }
    }
}
