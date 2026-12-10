package service

import db.Users
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Instant

class PrizeService(
    private val tournaments: TournamentService,
    private val ratingPrizes: RatingPrizeService,
    private val clubs: ClubService,
    private val events: SpecialEventService? = null,
) {
    fun distributePrizes(now: Instant = Instant.now()) {
        tournaments.distributePrizes(now)
        ratingPrizes.distributeDailyPrizes(now)
        clubs.distributeWeeklyRewards(now)
        events?.distributePrizes(now)
    }

    fun pendingPrizes(userId: Long, language: String = "ru"): List<UserPrize> {
        val tournamentPrizes = tournaments.pendingPrizes(userId, language)
        val rating = ratingPrizes.pendingPrizes(userId)
        val clubRewards = clubs.pendingRewards(userId)
        val eventPrizes = events?.pendingPrizes(userId, language) ?: emptyList()
        return (tournamentPrizes + rating + clubRewards + eventPrizes)
            .sortedWith(compareByDescending<UserPrize> { it.coins ?: 0 }.thenBy { it.rank })
    }

    fun claimPrize(
        userId: Long,
        prizeId: Long,
        fishing: FishingService,
        source: PrizeSource? = null,
    ): Pair<List<FishingService.LureDTO>, Long?> = transaction {
        // Serialize claims by account and commit the grant and claimed flag together.
        Users.select { Users.id eq userId }.forUpdate().single()
        val prizeSource = source ?: when {
            events?.isEncodedPrizeId(prizeId) == true -> PrizeSource.EVENT
            prizeId < 0 -> PrizeSource.RATING
            clubs.hasPendingReward(userId, prizeId) -> PrizeSource.CLUB
            else -> PrizeSource.TOURNAMENT
        }
        when (prizeSource) {
            PrizeSource.EVENT -> checkNotNull(events).claimPrize(userId, prizeId, fishing)
            PrizeSource.RATING -> {
                require(prizeId < 0 && events?.isEncodedPrizeId(prizeId) != true)
                val coins = if (prizeId == RATING_AGGREGATE_PRIZE_ID) ratingPrizes.claimAll(userId)
                else ratingPrizes.claimPrize(userId, -prizeId)
                if (coins > 0) {
                    fishing.addCoins(userId, coins)
                    clubs.addContribution(userId, coins)
                }
                Pair(emptyList(), null)
            }
            PrizeSource.CLUB -> {
                val coins = clubs.claimReward(userId, prizeId)
                if (coins > 0) fishing.addCoins(userId, coins)
                Pair(emptyList(), null)
            }
            PrizeSource.TOURNAMENT -> tournaments.claimPrize(userId, prizeId, fishing)
        }
    }
}
