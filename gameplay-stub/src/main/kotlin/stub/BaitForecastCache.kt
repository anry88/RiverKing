package stub

import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** One sequential worker shares public forecasts. Shop items have localized names but no codes. */
class BaitForecastCache(private val clock: Clock = Clock.systemUTC()) {
    data class Advice(val effectiveness: Map<String, String>, val names: Set<String>)
    private data class Snapshot(val until: Instant, val byLocation: Map<Long, Advice>)
    private val regular = mutableMapOf<String, Snapshot>()
    private val events = mutableMapOf<String, Snapshot>()
    private val log = LoggerFactory.getLogger("BaitForecastCache")

    suspend fun forLocation(api: GameApi, language: String, location: JsonObject): Advice? {
        val id = location.long("id")
        val event = location.bool("isEvent")
        val cache = if (event) events else regular
        val now = clock.instant()
        cache[language]?.takeIf { now < it.until }?.byLocation?.get(id)?.let { return it }

        val sites = if (event) eventPage(api, id) else api.get("/api/guide").jsonObject.items("locations")
        val forecasts = sites.associate { site ->
            val eligible = site.items("baitForecasts").filter {
                it.string("effectiveness") in setOf("good", "moderate")
            }
            site.long("id") to Advice(eligible.associate { it.string("code") to it.string("effectiveness") },
                eligible.map { it.string("name") }.toSet())
        }
        cache[language] = Snapshot(now.plus(Duration.ofHours(1)), forecasts)
        log.info("Bait forecast language={} event={} locations={}", language, event, forecasts.size)
        return forecasts[id]
    }

    private suspend fun eventPage(api: GameApi, id: Long): List<JsonObject> {
        var offset = 0L
        while (true) {
            val path = "/api/guide/event-locations" + if (offset == 0L) "" else "?offset=$offset"
            val page = api.get(path).jsonObject
            val sites = page.items("locations")
            if (sites.any { it.long("id") == id }) return sites
            offset = page["nextOffset"]?.jsonPrimitive?.longOrNull?.takeIf { it > offset } ?: return emptyList()
        }
    }
}
