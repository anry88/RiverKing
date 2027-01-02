package app

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import service.CraftingService
import service.FishingBook
import service.FishingService
import java.util.UUID

internal class FishingBookBot(private val bot: TelegramBot, private val fishing: FishingService) {
    private val crafting = CraftingService()
    private val book = FishingBook(fishing, crafting)
    private data class View(
        val page: String, val offset: Int = 0, val count: Int = 1, val search: String = "", val group: String = "",
        val back: View? = null, val choosingRarity: Boolean = false,
        val eventsOnly: Boolean = false,
    )
    private data class Action(val view: View, val craft: CraftingService.Request? = null, val select: Long? = null)
    private data class Menu(val owner: Long, val chat: Long, val actions: List<Action>)
    // Keep Telegram payloads short. A callback can replay only a button issued for this player and chat.
    private val menus = object : LinkedHashMap<String, Menu>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Menu>?) = size > 2048
    }

    suspend fun show(uid: Long, chat: Long, lang: String, page: String = "pick", query: String = "",
                     edit: Long? = null, callback: String? = null, prefix: String? = null, reply: Long? = null) {
        fun t(ru: String, en: String) = if (lang == "en") en else ru
        val menu = callback?.let { synchronized(menus) { menus[it.substringBefore('.')] } }
        if (menu != null && (menu.owner != uid || menu.chat != chat)) return
        val action = callback?.substringAfter('.')?.toIntOrNull()?.let { menu?.actions?.getOrNull(it) }
        var note = if (callback != null && action == null) t("Меню обновлено", "Menu refreshed") else prefix
        var v = action?.view ?: View(page, search = query.take(64))
        try {
            action?.select?.let {
                fishing.setLure(uid, it)
                note = t("Приманка выбрана", "Bait selected")
            }
            action?.craft?.let {
                val result = crafting.execute(uid, it)
                note = t("Готово", "Crafted") + " +${result.quantity}"
                v = View(v.page)
            }
        } catch (_: CraftingService.Rejected) {
            note = t("Запасы или рецепт изменились. Проверьте расход.", "Supplies or recipe changed. Check the cost.")
            v = View("work")
        } catch (_: IllegalArgumentException) {
            note = t("Проверьте запас и завершите заброс.", "Check your stock and finish the cast.")
        }
        val data = book.page(uid, v.page, v.count)
        val token = UUID.randomUUID().toString().replace("-", "").take(20)
        val actions = mutableListOf<Action>()
        val keyboard = mutableListOf<List<InlineKeyboardButton>>()
        fun button(label: String, a: Action): InlineKeyboardButton {
            actions.add(a)
            return InlineKeyboardButton(label.take(60), "/bk $uid:$token.${actions.lastIndex}")
        }
        fun link(label: String, dest: View) = button(label, Action(dest))
        val text = StringBuilder()
        if (note != null) text.appendLine(note)
        if (v.page == "pick") {
            val current = data.currentBait ?: t("не выбрана", "not selected")
            text.appendLine(t("Текущая приманка: $current", "Current bait: $current"))
        } else text.appendLine(data.title)
        if (v.page == "work") text.appendLine(t(
            "Выберите приманку. Для крафта нужны рыба из садка и монеты.",
            "Choose a bait to craft with fish from your keepnet and coins.",
        ))
        if (data.intro.isNotBlank()) text.appendLine(data.intro)
        data.quote?.let { q ->
            text.appendLine(t("Партий", "Batches") + " ${q.batches} · MAX ${q.availableBatches}")
            keyboard.add(buildList {
                if (v.count > 1) add(link("−", v.copy(count = v.count - 1)))
                if (v.count < q.availableBatches) {
                    add(link("+", v.copy(count = v.count + 1)))
                    add(link("MAX", v.copy(count = q.availableBatches)))
                }
                if (v.count <= q.availableBatches) add(button(t("Сделать", "Craft") + " ×${q.quantity}", Action(v,
                    craft = CraftingService.Request(q.version, q.lureId, q.batches, UUID.randomUUID().toString()))))
            })
        }
        val all = t("Все", "All")
        val back = t("‹ Назад", "‹ Back")
        val waters = t("Водоёмы", "Waters")
        val baits = t("Приманки", "Baits")
        val fish = t("Рыбы", "Fish")
        val rods = t("Удочки", "Rods")
        val section = when {
            v.page.startsWith("f.") -> "fish"
            v.page.startsWith("w.") -> "waters"
            v.page.startsWith("b.") -> "baits"
            else -> null
        }
        val waterFish = section == "waters" && v.page.endsWith(".fish")
        if (section == "waters") {
            val base = v.page.removeSuffix(".fish")
            keyboard.add(listOf(
                link(if (waterFish) baits else "✓ $baits", v.copy(page = base, offset = 0)),
                link(if (waterFish) "✓ $fish" else fish, v.copy(page = "$base.fish", offset = 0)),
            ))
        }
        if (v.page == "waters") {
            val selected = data.filters.firstOrNull { it.group == v.group } ?: data.filters.first()
            v = v.copy(group = selected.group)
            keyboard.add(data.filters.map { filter ->
                link(if (filter == selected) "✓ ${filter.label}" else filter.label, v.copy(group = filter.group))
            })
        }
        val rows = if (v.page in listOf("fish", "baits", "waters", "work")) data.rows.filter { row ->
            (!v.eventsOnly || row.eventWaters.isNotEmpty()) && (v.group.isBlank() || row.group == v.group) &&
                (listOf(row.label, row.detail, row.group) + row.eventWaters).any { it.contains(v.search, ignoreCase = true) }
        } else data.rows
        val pageSize = when {
            waterFish || v.page == "fish" || v.page == "baits" -> 10
            v.page == "work" -> 5
            else -> null
        }
        val offset = if (v.offset in rows.indices) v.offset else 0
        val visible = if (pageSize == null) rows else rows.drop(offset).take(pageSize)
        fun choices() {
            keyboard.addAll(visible.map { row -> link(row.label, View(requireNotNull(row.target), back = v)) }.chunked(2))
        }
        if (rows.isEmpty() && data.quote == null && v.page != "pick" && !v.choosingRarity)
            text.appendLine(t("Ничего не найдено", "No matches"))
        when {
            v.page == "pick" -> {
                text.appendLine(if (rows.isEmpty()) t("У вас нет приманок", "You don't have any baits")
                    else t("Выберите приманку:", "Choose a bait:"))
                rows.forEach { text.appendLine(it.label) }
                keyboard.addAll(rows.map { button(it.label, Action(View("pick"), select = requireNotNull(it.lureId))) }.chunked(2))
            }
            waterFish -> {
                text.appendLine().appendLine(fish)
                fun label(row: FishingBook.Row) = if (row.caughtHere == true) "✓ ${row.label}" else row.label
                visible.forEach { row -> text.appendLine("${label(row)} · ${row.group}") }
                keyboard.addAll(visible.map { row -> link(label(row), View(requireNotNull(row.target), back = v)) }.chunked(2))
            }
            section != null -> {
                if (section != "fish") text.appendLine().appendLine(if (section == "waters") baits else waters)
                rows.forEachIndexed { i, row ->
                    if (section == "fish" && rows.getOrNull(i - 1)?.group != row.group)
                        text.appendLine().appendLine(row.group)
                    text.appendLine(row.label)
                }
                if (section == "fish" && rows.none { it.target?.startsWith("w.") == true })
                    text.appendLine().appendLine(waters).appendLine(t("Нет доступных водоёмов", "No waters available"))
                keyboard.add(listOf(link(back, v.back ?: View(section))))
            }
            v.page == "waters" -> {
                if (rows.isNotEmpty()) text.appendLine(t("Выберите водоём, чтобы посмотреть приманки и рыб.",
                    "Choose a fishing spot to see its baits and fish."))
                keyboard.addAll(visible.map { row ->
                    val label = if (row.detail.isBlank()) row.label else "⭐ ${row.label}"
                    link(label, View(requireNotNull(row.target), back = v))
                }.chunked(2))
            }
            v.page == "baits" -> {
                visible.forEachIndexed { i, row ->
                    if (visible.getOrNull(i - 1)?.group != row.group) text.appendLine().appendLine(row.group)
                    text.appendLine(row.label)
                }
                choices()
            }
            v.choosingRarity -> {
                text.appendLine(t("Выберите редкость", "Choose a rarity"))
                fun filter(group: String, label: String) = link(label, v.copy(offset = 0, group = group, choosingRarity = false))
                keyboard.add(listOf(filter("", all)))
                keyboard.addAll(data.filters.map { filter(it.group, it.label) }.chunked(2))
                keyboard.add(listOf(link(back, v.copy(choosingRarity = false))))
            }
            v.page == "fish" -> {
                val filter = data.filters.firstOrNull { it.group == v.group }?.label ?: all
                keyboard.add(buildList {
                    add(link(t("Редкость", "Rarity") + " · $filter ▾", v.copy(choosingRarity = true)))
                    if (v.eventsOnly || data.rows.any { it.eventWaters.isNotEmpty() }) {
                        val events = t("Событийные", "Event fish")
                        add(link(if (v.eventsOnly) "✓ $events" else events, v.copy(offset = 0, eventsOnly = !v.eventsOnly)))
                    }
                })
                visible.forEach { row ->
                    val event = if (row.eventWaters.isEmpty()) "" else t(" · Событие", " · Event")
                    text.appendLine("${row.label} · ${row.group}$event")
                }
                choices()
            }
            v.page == "rods" -> rows.forEach { row ->
                text.appendLine().appendLine(row.label)
                text.appendLine(row.detail.replaceFirst("\n", t("\nБонус — ", "\nBonus — ")))
            }
            v.page == "work" -> {
                val groups = data.rows.map { it.group }.distinct()
                if (groups.size > 1) {
                    val next = groups.getOrNull(groups.indexOf(v.group) + 1).orEmpty()
                    keyboard.add(listOf(link(t("Фильтр", "Filter") + " · " + v.group.ifEmpty { all } + " ›",
                        v.copy(offset = 0, group = next)), link(all, v.copy(offset = 0, group = "", search = ""))))
                }
                visible.forEach { row ->
                    keyboard.add(listOf(link(row.label + " · " + row.detail.substringAfter(" · "), View(requireNotNull(row.target)))))
                }
            }
            v.page == "keep" -> rows.forEachIndexed { index, row ->
                if (rows.getOrNull(index - 1)?.group != row.group) text.appendLine().appendLine(row.group)
                text.append(row.label)
                if (rows.getOrNull(index + 1)?.group == row.group) text.append(" · ") else text.appendLine()
            }
            data.quote != null -> {
                rows.forEach { row ->
                    text.appendLine(row.label)
                    if (row.detail.isNotBlank()) text.appendLine(row.detail)
                }
                keyboard.add(listOf(link("‹ " + t("Мастерская", "Workshop"), View("work"))))
            }
        }
        if (!v.choosingRarity && pageSize != null && rows.size > pageSize) {
            text.appendLine("\n${offset + 1}–${offset + visible.size} / ${rows.size}")
            keyboard.add(buildList {
                if (offset > 0) add(link("‹", v.copy(offset = offset - pageSize)))
                if (offset + pageSize < rows.size) add(link("›", v.copy(offset = offset + pageSize)))
            })
        }
        if (waterFish) keyboard.add(listOf(link(back, v.back ?: View("waters"))))
        if (!v.choosingRarity && v.page in listOf("baits", "fish", "waters", "rods")) {
            keyboard.add(listOf(link(baits, View("baits")), link(fish, View("fish")),
                link(waters, View("waters")), link(rods, View("rods"))))
        }
        synchronized(menus) { menus[token] = Menu(uid, chat, actions) }
        val markup = Json.encodeToString(InlineKeyboardMarkup(keyboard.filter { it.isNotEmpty() }))
        if (edit != null) bot.editMessageText(chat, edit, text.toString(), markup)
        else bot.sendMessage(chat, text.toString(), markup, reply)
    }
}
