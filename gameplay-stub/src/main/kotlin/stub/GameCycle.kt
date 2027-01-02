package stub

import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory

// Within a size, prefer fresh water when both types are compatible.
private val baitPacksByPriority = listOf(
    "fresh_crate_l", "salt_crate_l",
    "fresh_stock_m", "salt_stock_m",
    "fresh_topup_s", "salt_topup_s",
)

class GameCycle(
    private val api: GameApi,
    private val recipes: RecipeCache = RecipeCache(),
    private val forecasts: BaitForecastCache = BaitForecastCache(),
    private val chooseLure: (List<JsonObject>) -> JsonObject = { it.random() },
) {
    enum class Result { CAUGHT, ESCAPED, BUSY, NO_BAIT, NO_BITE, CANCELLED }

    suspend fun run(): Result = try {
        joinClubIfNeeded()
        var profile = claimRewards()
        val locations = profile.items("locations")
        val index = locations.indexOfFirst { it.long("id") == profile.long("locationId") }
        val first = locations.first { it.bool("unlocked") }
        val target = locations.getOrNull(index + 1)?.takeIf { index >= 0 && it.bool("unlocked") } ?: first
        val location = try {
            api.post("/api/location/${target.long("id")}")
            target
        } catch (e: ApiError) {
            if (e.code !in listOf("event_inactive", "event_requires_club", "locked")) throw e
            profile = api.get("/api/me").jsonObject
            val fallback = profile.items("locations").first { it.bool("unlocked") && !it.bool("isEvent") }
            api.post("/api/location/${fallback.long("id")}")
            fallback
        }
        if (!prepareBait(profile, location)) Result.NO_BAIT
        else {
            val cast = api.post("/api/bot/cast").jsonObject
            when (cast["outcome"]?.jsonPrimitive?.contentOrNull) {
                "NO_BITE" -> Result.NO_BITE
                "CANCELLED" -> Result.CANCELLED
                else -> if (cast.bool("caught")) Result.CAUGHT else Result.ESCAPED
            }
        }
    } catch (e: ApiError) {
        if (e.code == "casting") Result.BUSY else throw e
    }

    private suspend fun joinClubIfNeeded() {
        if (api.get("/api/club") != JsonNull) return
        for (club in api.get("/api/club/search").jsonArray) {
            try {
                api.post("/api/club/${club.jsonObject.long("id")}/join")
                return
            } catch (e: ApiError) {
                if (e.code == "already_in_club") return
                if (e.status !in listOf(404, 409)) throw e
            }
        }
    }

    private suspend fun claimRewards(): JsonObject {
        for (prize in api.get("/api/prizes").jsonArray) api.post("/api/prizes/${prize.jsonObject.long("id")}/claim")
        if (api.get("/api/referrals/rewards").jsonArray.isNotEmpty()) api.post("/api/referrals/rewards/claim")
        api.get("/api/quests")
        for (achievement in api.get("/api/achievements").jsonArray.map { it.jsonObject }.filter { it.bool("claimable") }) {
            api.post("/api/achievements/${achievement.string("code")}/claim")
        }
        val profile = api.get("/api/me").jsonObject
        if (!profile.bool("dailyAvailable")) return profile
        api.post("/api/daily")
        return api.get("/api/me").jsonObject
    }

    private suspend fun prepareBait(profile: JsonObject, location: JsonObject): Boolean {
        val planned = profile["capabilities"]?.jsonObject?.bool("serverBites") == true
        val advice = if (planned) {
            val language = profile["language"]?.jsonPrimitive?.contentOrNull ?: "ru"
            forecasts.forLocation(api, language, location)?.takeIf { it.effectiveness.isNotEmpty() } ?: return false
        } else null
        val allowed = advice?.names ?: if (location.bool("isEvent")) null else {
            val guide = api.get("/api/guide").jsonObject
            guide.items("fish").filter { fish -> fish["locationIds"]!!.jsonArray.any { it.jsonPrimitive.long == location.long("id") } }
                .flatMap { it["lures"]!!.jsonArray.map { name -> name.jsonPrimitive.content } }.toSet()
        }
        fun available(lures: List<JsonObject>) = lures.filter { lure ->
            lure.long("qty") > 0 && when {
                advice != null -> lure["code"]?.jsonPrimitive?.contentOrNull in advice.effectiveness.keys
                allowed != null -> (lure["displayName"] ?: lure["name"])?.jsonPrimitive?.content in allowed
                else -> true
            }
        }

        val decision = advice?.let { recipes.prepare(api, profile, it.effectiveness.keys) }
        var currentId = profile["currentLureId"]?.jsonPrimitive?.longOrNull
        var candidates = available(decision?.lures ?: profile.items("lures"))
        if (decision?.canBuy ?: candidates.isEmpty()) {
            val packs = api.get("/api/shop").jsonArray.flatMap { it.jsonObject.items("packs") }
                .associateBy { it.string("id") }
            val balance = profile.long("coins")
            val pack = baitPacksByPriority.asSequence().mapNotNull(packs::get).firstOrNull { pack ->
                val price = pack["coinPrice"]?.jsonPrimitive?.longOrNull ?: return@firstOrNull false
                price in 1..balance && pack.items("items").any { item ->
                    item.long("qty") > 0 && (allowed == null || item.string("name") in allowed)
                }
            }
            if (pack != null) {
                val purchase = api.post("/api/shop/${pack.string("id")}/coins").jsonObject
                candidates = available(purchase.items("lures"))
                if ("currentLureId" in purchase) currentId = purchase["currentLureId"]?.jsonPrimitive?.longOrNull
            }
        }
        if (candidates.isEmpty()) return false
        val selected = chooseLure(candidates)
        val chosen = selected.long("id")
        if (chosen != currentId) api.post("/api/lure/$chosen")
        if (advice != null) {
            val code = selected.string("code")
            LoggerFactory.getLogger("GameCycle").info("Bait selected location={} code={} quality={}",
                location.long("id"), code, advice.effectiveness.getValue(code))
        }
        return true
    }
}
