package db

import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import java.time.Instant
import java.util.UUID

/** Transaction-local storage for the RIV-32 resolver. It never serializes the future result. */
internal object BaitCastStore {
    sealed interface Result
    data class Bite(val fishId: Long, val weight: Double, val waitSeconds: Int) : Result {
        init {
            require(fishId > 0 && weight.isFinite() && weight > 0 && waitSeconds in 5..30)
        }
    }
    data object NoBite : Result

    fun record(
        id: UUID, userId: Long, locationId: Long, lureId: Long, start: Instant, result: Result,
    ) {
        val bite = result as? Bite
        BaitActiveCasts.insert {
            it[castId] = id
            it[user] = userId
            it[location] = locationId
            it[lure] = lureId
            it[version] = BaitCatalog.VERSION
            it[startedAt] = start
            it[deadline] = start.plusSeconds(30)
            it[outcome] = if (bite == null) "NO_BITE" else "BITE"
            it[biteAt] = bite?.let { hit -> start.plusSeconds(hit.waitSeconds.toLong()) }
            it[fish] = bite?.fishId
            it[weight] = bite?.weight
        }
    }

    /** Caller supplies server time. An unknown, foreign or still waiting cast reveals nothing. */
    fun visibleResult(id: UUID, userId: Long, now: Instant): Result? = with(BaitActiveCasts) {
        val row = selectAll().where { (castId eq id) and (user eq userId) }.singleOrNull()
            ?: return null
        val hit = row[biteAt]
        if (now < (hit ?: row[deadline])) return null
        if (hit == null) return NoBite
        return Bite(row[fish]!!.value, row[weight]!!, (hit.epochSecond - row[startedAt].epochSecond).toInt())
    }
}
