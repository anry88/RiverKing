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
    private data class View(val page: String, val offset: Int = 0, val count: Int = 1, val search: String = "", val group: String = "")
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
        text.appendLine(data.title)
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
        val pick = v.page == "pick"
        val baitCard = v.page.startsWith("b.")
        val waters = v.page == "waters" || v.page.startsWith("w.") || baitCard
        if (baitCard) text.appendLine().appendLine(t("Водоёмы", "Waters"))
        val workshop = v.page == "work" || data.quote != null
        val fishCard = v.page.startsWith("f.")
        val compact = pick || waters || fishCard || v.page == "keep" || data.quote != null
        val groups = data.rows.map { it.group }.distinct().filter { it.isNotBlank() }
        if (!compact && groups.size > 1) {
            val next = groups.getOrNull(groups.indexOf(v.group) + 1).orEmpty()
            keyboard.add(listOf(link(t("Фильтр", "Filter") + " · " + v.group.ifEmpty { t("Все", "All") } + " ›",
                v.copy(offset = 0, group = next)), link(t("Все", "All"), v.copy(offset = 0, group = "", search = ""))))
        }
        val rows = if (compact && v.page != "waters") data.rows else data.rows.filter { (v.group.isBlank() || it.group == v.group) &&
            listOf(it.label, it.detail, it.group).any { s -> s.contains(v.search, ignoreCase = true) } }
        val offset = if (v.offset in rows.indices) v.offset else 0
        if (rows.isEmpty() && data.quote == null) text.appendLine(t("Ничего не найдено", "No matches"))
        val visible = if (compact) rows else rows.drop(offset).take(5)
        visible.forEachIndexed { index, row ->
            val n = index + 1
            when {
                pick && row.lureId != null -> keyboard.add(listOf(button(row.label, Action(View("pick"), select = row.lureId))))
                fishCard && row.target != null -> {
                    val bait = row.target.startsWith("b.")
                    if (bait && index == 0) text.appendLine().appendLine(row.group)
                    keyboard.add(listOf(link(if (bait) row.label else "📍 ${row.label}", View(row.target))))
                }
                v.page == "baits" && row.target != null -> keyboard.add(listOf(link("${row.label} · ${row.group}", View(row.target))))
                waters && row.target != null -> keyboard.add(listOf(link(row.label, View(row.target))))
                v.page == "work" && row.target != null -> keyboard.add(listOf(link(row.label + " · " + row.detail.substringAfter(" · "), View(row.target))))
                v.page == "keep" -> {
                    if (rows.getOrNull(index - 1)?.group != row.group) text.appendLine().appendLine(row.group)
                    text.append(row.label)
                    if (rows.getOrNull(index + 1)?.group == row.group) text.append(" · ") else text.appendLine()
                }
                data.quote != null -> {
                    text.appendLine(row.label)
                    if (row.detail.isNotBlank()) text.appendLine(row.detail)
                }
                else -> {
                    text.appendLine("\n$n. ${row.label}" + if (row.group.isBlank()) "" else " · ${row.group}")
                    if (row.detail.isNotBlank()) text.appendLine(row.detail.take(380))
                    if (row.target != null) keyboard.add(listOf(link("$n. ${row.label} ›", View(row.target))))
                }
            }
        }
        if (!compact && rows.size > 5) {
            text.appendLine("\n${offset + 1}–${minOf(rows.size, offset + 5)} / ${rows.size}")
            keyboard.add(buildList {
                if (offset > 0) add(link("‹", v.copy(offset = offset - 5)))
                if (offset + 5 < rows.size) add(link("›", v.copy(offset = offset + 5)))
            })
        }
        if (data.quote != null) keyboard.add(listOf(link("‹ " + t("Мастерская", "Workshop"), View("work"))))
        if (!pick && !workshop && v.page != "keep") {
            keyboard.add(listOf(link(t("Приманки", "Baits"), View("baits")), link(t("Рыбы", "Fish"), View("fish")),
                link(t("Водоёмы", "Waters"), View("waters")), link(t("Удочки", "Rods"), View("rods"))))
        }
        synchronized(menus) { menus[token] = Menu(uid, chat, actions) }
        val markup = Json.encodeToString(InlineKeyboardMarkup(keyboard.filter { it.isNotEmpty() }))
        if (edit != null) bot.editBook(chat, edit, text.toString(), markup)
        else bot.sendMessage(chat, text.toString(), markup, reply)
    }
}
