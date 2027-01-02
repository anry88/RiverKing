package com.riverking.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.riverking.mobile.auth.*
import io.ktor.client.plugins.ClientRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

class FishingBookActions(
    val load: suspend (String, Int) -> BookPage,
    val craft: suspend (CraftOrder) -> Crafted,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FishingBookSheet(me: MeResponseDto, book: FishingBookActions, initial: String,
                              dismiss: () -> Unit, select: ((Long) -> Unit)? = null) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = RiverPanelRaised,
        shape = RiverSheetShape, dragHandle = { RiverSheetDragHandle() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        FishingBookScreen(me, book, Modifier, initial, select)
    }
}

@Composable
internal fun FishingBookScreen(
    me: MeResponseDto, book: FishingBookActions, modifier: Modifier,
    initial: String = "baits", select: ((Long) -> Unit)? = null, rods: (@Composable () -> Unit)? = null,
) {
    fun t(ru: String, en: String) = if (me.language == "en") en else ru
    val sections = buildMap {
        if (initial != "baits") return@buildMap
        put("baits", t("Приманки", "Baits"))
        put("fish", t("Рыбы", "Fish"))
        put("waters", t("Водоёмы", "Waters"))
        if (rods != null) put("rods", t("Удочки", "Rods"))
    }
    var path by rememberSaveable(me.id, initial) { mutableStateOf(listOf(initial)) }
    val key = path.last()
    val monochrome = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    val baitCard = key.startsWith("b.")
    val waterPage = key == "waters" || key.startsWith("w.")
    val fishCard = key.startsWith("f.")
    val searchable = !waterPage && !baitCard && key != "pick" && !fishCard && key != "keep" && !key.startsWith("r.")
    var count by rememberSaveable(key) { mutableIntStateOf(1) }
    var revision by remember { mutableIntStateOf(0) }
    var page by remember(key, count, revision, me.language) { mutableStateOf<BookPage?>(null) }
    var failed by remember(key, count, revision, me.language) { mutableStateOf(false) }
    var search by remember(key) { mutableStateOf("") }
    var group by remember(key) { mutableStateOf("") }
    var waterGroup by rememberSaveable(me.id, me.language, path.first()) { mutableStateOf("") }
    var caught by remember(key) { mutableStateOf(false) }
    var notice by remember(key) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var operation by rememberSaveable(me.id, key) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val locked = busy || operation != null
    fun navigate(next: List<String>) {
        if (!locked) path = next.takeLast(24)
    }
    BackHandler(path.size > 1 && !locked) { navigate(path.dropLast(1)) }
    LaunchedEffect(key, count, revision, me.language) {
        if (key == "rods") return@LaunchedEffect
        try {
            page = book.load(key, count)
            list.scrollToItem(0)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    fun send(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                action()
                operation = null
                revision++
            } catch (e: CancellationException) {
                throw e
            } catch (_: ClientRequestException) {
                operation = null
                notice = t("Проверьте рецепт и запас.", "Check your recipe and supplies.")
                revision++
            } catch (_: Exception) {
                notice = t("Нет ответа. Повторите той же кнопкой.", "No response. Retry with the same button.")
            } finally {
                busy = false
            }
        }
    }
    val bounds = when {
        initial == "baits" -> modifier
        key == "pick" || key == "keep" -> modifier.heightIn(max = 560.dp)
        else -> modifier.fillMaxHeight(0.93f)
    }
    Column(bounds.fillMaxWidth()) {
        if (sections.isNotEmpty()) {
            Text(t("Каталог", "Catalog"), Modifier.padding(start = 15.dp, top = 16.dp, bottom = 12.dp),
                style = MaterialTheme.typography.headlineMedium, letterSpacing = (-1).sp)
            RiverTabs(sections, path.first(), enabled = !locked) { navigate(listOf(it)) }
        }
        if (key == "pick" || path.size > 1) {
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (key == "pick") OutlinedButton(enabled = !locked, onClick = { navigate(path + "work") }) {
                    Text(t("Мастерская", "Workshop"))
                }
                if (path.size > 1) TextButton(enabled = !locked, onClick = { navigate(path.dropLast(1)) }) { Text(t("Назад", "Back")) }
            }
        }
        if (key == "rods") {
            rods?.invoke()
            return@Column
        }
        val data = page
        when {
            failed -> TextButton(onClick = { revision++ }) { Text(t("Не удалось загрузить. Повторить", "Loading failed. Retry")) }
            data == null -> CircularProgressIndicator(Modifier.padding(16.dp))
            else -> LazyColumn(Modifier.weight(1f, fill = false), state = list, contentPadding = PaddingValues(
                horizontal = if (key == "pick" || key == "keep") 20.dp else 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val selectedWater = if (key == "waters") {
                    data.filters.firstOrNull { it.group == waterGroup } ?: data.filters.firstOrNull()
                } else null
                item {
                    if (selectedWater != null) {
                        RiverTabs(data.filters.associate { it.group to it.label }, selectedWater.group, segmented = true) {
                            waterGroup = it
                        }
                    }
                    if (key !in sections) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (baitCard) {
                            val code = key.substringAfter('.').substringBefore('.')
                            AsyncImage("file:///android_asset/baits/$code.webp", contentDescription = null,
                                modifier = Modifier.size(64.dp))
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(data.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    if (key.startsWith("w.")) {
                        val base = key.removeSuffix(".fish")
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(base to t("Приманки", "Baits"), "$base.fish" to t("Рыбы", "Fish")).forEach { (dest, label) ->
                                FilterChip(
                                    selected = key == dest,
                                    onClick = { if (key != dest) navigate(path.dropLast(1) + dest) },
                                    modifier = Modifier.weight(1f),
                                    enabled = !locked,
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                    if (notice.isNotEmpty()) Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = RiverAmber)
                    if (data.intro.isNotEmpty()) {
                        Text(data.intro, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (baitCard) Text(t("Водоёмы", "Waters"), Modifier.padding(top = 16.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    data.quote?.let { q ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !locked && count > 1, onClick = { count-- }) { Text("−") }
                            Text(t("Партий", "Batches") + " $count")
                            TextButton(enabled = !locked && count < q.availableBatches, onClick = { count++ }) { Text("+") }
                            TextButton(enabled = !locked && q.availableBatches > 0, onClick = { count = q.availableBatches }) {
                                Text("MAX ${q.availableBatches}")
                            }
                        }
                        Button(enabled = !busy && (operation != null || count <= q.availableBatches),
                            modifier = Modifier.fillMaxWidth(), onClick = {
                                val id = operation ?: UUID.randomUUID().toString()
                                operation = id
                                send {
                                    val result = book.craft(CraftOrder(q.version, q.lureId, q.batches, id))
                                    notice = t("Готово", "Crafted") + " +${result.quantity}"
                                    count = 1
                                }
                            }) {
                            Text((if (operation != null) t("Повторить", "Retry") else t("Сделать", "Craft")) + " ×${q.quantity}")
                        }
                    }
                    if (searchable) OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(t("Поиск", "Search")) })
                    val filters = data.filters.ifEmpty {
                        data.rows.map { it.group }.distinct().filter { it.isNotBlank() }.map { BookFilter(it, it) }
                    }
                    if (searchable && (filters.size > 1 || key == "fish")) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (key == "fish") FilterChip(caught, { caught = !caught }, { Text(t("Пойманные", "Caught")) })
                            FilterChip(group.isEmpty(), { group = "" }, { Text(t("Все", "All")) })
                            filters.forEach { filter ->
                                FilterChip(group == filter.group, { group = filter.group }, { Text(filter.label) })
                            }
                        }
                    }
                }
                val rows = data.rows.filter { r ->
                    (selectedWater == null || r.group == selectedWater.group) &&
                        (group.isBlank() || group == r.group) &&
                        (!caught || r.target?.substringAfter('.')?.toLongOrNull() in me.caughtFishIds) &&
                        listOf(r.label, r.group, r.detail).any { it.contains(search.trim(), ignoreCase = true) }
                }.let { visible ->
                    if (key == "waters") visible.sortedByDescending { it.detail.isNotBlank() } else visible
                }
                if (rows.isEmpty() && data.quote == null) item {
                    Text(if (key == "pick") t("Нет приманок", "No baits left") else t("Ничего не найдено", "No matches"))
                }
                if (key == "keep") {
                    rows.groupBy { it.group }.forEach { (group, fish) ->
                        item {
                            Text(group, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                fish.forEach { row ->
                                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                        AsyncImage("file:///android_asset/${row.image}.webp", null, Modifier.size(42.dp))
                                        Text(row.label, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                } else if (key == "pick") items(rows) { row ->
                    PickerRow(row.label, "", enabled = !locked && row.lureId != null,
                        selected = me.currentLureId == row.lureId, image = row.image) {
                        row.lureId?.let { select?.invoke(it) }
                    }
                } else itemsIndexed(rows) { index, row ->
                    if (fishCard && row.group.isNotBlank() && row.group != rows.getOrNull(index - 1)?.group) {
                        Text(row.group, Modifier.padding(top = 6.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    val color = when (row.effectiveness) {
                        "weak", "none" -> RiverAmber
                        null -> RiverMist
                        else -> RiverMoss
                    }
                    val art = row.image?.let { "file:///android_asset/$it.webp" }
                        ?: if (row.target?.startsWith("f.") == true) fishAssetModel(row.label) else null
                    val missing = row.caughtHere == false
                    val catchStatus = when (row.caughtHere) {
                        true -> t("Поймана здесь", "Caught here")
                        false -> t("Ещё не поймана здесь", "Not caught here yet")
                        null -> null
                    }
                    val landscape = if (key == "waters") {
                        val id = row.target?.removePrefix("w.")?.toLongOrNull()
                        val owned = me.locations.firstOrNull { it.id == id }
                        locationArtwork(row.label, row.locationImageUrl ?: owned?.imageUrl)
                    } else null
                    if (index > 0) HorizontalDivider()
                    Row(Modifier.fillMaxWidth().semantics {
                        if (catchStatus != null) stateDescription = catchStatus
                    }.clickable(enabled = !locked && row.target != null) {
                        row.target?.let { navigate(path + it) }
                    }.padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        if (landscape != null) AsyncImage(landscape, null,
                            Modifier.fillMaxWidth(.4f).aspectRatio(1.93f).clip(RoundedCornerShape(13.dp)),
                            contentScale = ContentScale.Crop)
                        else if (art != null) AsyncImage(art, contentDescription = null,
                            colorFilter = if (missing) monochrome else null, modifier = Modifier.size(72.dp))
                        Column(Modifier.weight(1f)) {
                            if (!fishCard && selectedWater == null && row.group.isNotBlank()) {
                                Text(row.group, color = color, style = MaterialTheme.typography.labelMedium)
                            }
                            Text(row.label, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 20.sp)
                            if (key == "waters" && row.detail.isNotBlank()) {
                                Row(Modifier.padding(top = 6.dp).background(RiverEvent, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    RiverIcon(RiverGlyph.Calendar, 15.dp)
                                    Text(row.detail, style = MaterialTheme.typography.labelMedium)
                                }
                            } else if (key != "baits" && row.detail.isNotBlank()) {
                                Text(row.detail, color = color, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (row.caughtHere == true) Text("✓", color = RiverMoss, fontWeight = FontWeight.Bold)
                        if (row.target != null) RiverIcon(RiverGlyph.Right, 17.dp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> RiverTabs(
    labels: Map<T, String>, selected: T, enabled: Boolean = true, segmented: Boolean = false,
    badges: Set<T> = emptySet(), onSelect: (T) -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val frame = if (segmented) Modifier.border(1.dp, RiverOutline, shape) else Modifier.padding(horizontal = 9.dp)
    Row(Modifier.fillMaxWidth().then(frame), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEach { (id, label) ->
            val active = selected == id
            val color = if (!active) Color.Transparent else if (segmented) RiverSea else RiverLime
            val weight = if (segmented) 1f else (label.length + 5).toFloat()
            Box(Modifier.weight(weight).heightIn(min = 38.dp).clip(shape).background(color)
                .selectable(active, enabled, Role.Tab) { onSelect(id) }, contentAlignment = Alignment.Center) {
                if (id in badges) Box(Modifier.align(Alignment.TopEnd).padding(top = 5.dp, end = 10.dp).size(6.dp)
                    .background(RiverDanger, RoundedCornerShape(3.dp)))
                Text(label, color = if (active) RiverInk else RiverMist, fontSize = if (segmented) 14.sp else 13.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}
