package service

import db.*
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import support.testEnv

class TournamentServiceTest {
    @Test
    fun createAndList() {
        val env = testEnv("testdb")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        svc.createTournament(
            nameRu = "Тест",
            nameEn = "Test",
            start = now,
            end = now.plusSeconds(3600),
            fish = "Щука",
            location = "Пруд",
            metric = "largest",
            prizePlaces = 3,
            prizes = "[{\"pack\":\"fresh_topup_s\",\"qty\":1},{\"pack\":\"fresh_topup_s\",\"qty\":1},{\"pack\":\"fresh_topup_s\",\"qty\":1}]",
        )
        val list = svc.listTournaments()
        assertEquals(1, list.size)
        assertEquals("Тест", list[0].nameRu)
    }

    @Test
    fun updateAndDelete() {
        val env = testEnv("testdb2")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        val id = svc.createTournament(
            nameRu = "Ориг",
            nameEn = "Orig",
            start = now,
            end = now.plusSeconds(100),
            fish = null,
            location = null,
            metric = "count",
            prizePlaces = 1,
            prizes = "[{\"pack\":\"fresh_topup_s\",\"qty\":1}]",
        )
        var t = svc.getTournament(id)
        assertEquals("Ориг", t?.nameRu)
        svc.updateTournament(
            id,
            nameRu = "Нью",
            nameEn = "New",
            start = now,
            end = now.plusSeconds(200),
            fish = "Щука",
            location = "Река",
            metric = "largest",
            prizePlaces = 2,
            prizes = "[{\"pack\":\"fresh_topup_s\",\"qty\":1},{\"pack\":\"fresh_topup_s\",\"qty\":1}]",
        )
        t = svc.getTournament(id)
        assertEquals("Нью", t?.nameRu)
        svc.deleteTournament(id)
        assertEquals(0, svc.listTournaments().size)
    }

    @Test
    fun pastTournaments() {
        val env = testEnv("testdb3")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        svc.createTournament(
            nameRu = "Past",
            nameEn = "Past",
            start = now.minusSeconds(7200),
            end = now.minusSeconds(3600),
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 1,
            prizes = "[]",
        )
        svc.createTournament(
            nameRu = "Future",
            nameEn = "Future",
            start = now.plusSeconds(3600),
            end = now.plusSeconds(7200),
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 1,
            prizes = "[]",
        )
        val past = svc.pastTournaments()
        assertEquals(1, past.size)
        assertEquals("Past", past[0].nameEn)
    }

    @Test
    fun currentTournamentChoosesNewestActiveTournament() {
        val env = testEnv("testdb-current-overlap")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.parse("2026-04-20T12:00:00Z")
        svc.createTournament(
            nameRu = "Старый",
            nameEn = "Old",
            start = now.minusSeconds(7200),
            end = now.plusSeconds(7200),
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 1,
            prizes = "[]",
        )
        svc.createTournament(
            nameRu = "Новый",
            nameEn = "New",
            start = now.minusSeconds(3600),
            end = now.plusSeconds(7200),
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 1,
            prizes = "[]",
        )

        val current = svc.currentTournament(now)
        assertEquals("Новый", current?.nameRu)
    }

    @Test
    fun leaderboardCountHidesFishForUnrestrictedTournament() {
        val env = testEnv("testdb4")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        val tid = svc.createTournament(
            nameRu = "Турнир",
            nameEn = "Tournament",
            start = now.minusSeconds(60),
            end = now.plusSeconds(60),
            fish = null,
            location = null,
            metric = "count",
            prizePlaces = 1,
            prizes = "[]",
        )
        val t = svc.getTournament(tid)!!
        val uid = transaction {
            Users.insertAndGetId {
                it[tgId] = 1L
                it[level] = 1
                it[xp] = 0
                it[createdAt] = now
            }.value
        }
        val locId = transaction { Locations.select { Locations.name eq "Пруд" }.single()[Locations.id].value }
        val fishId = transaction { Fish.select { Fish.name eq "Плотва" }.single()[Fish.id].value }
        transaction {
            Catches.insert {
                it[Catches.userId] = uid
                it[Catches.fishId] = fishId
                it[Catches.weight] = 1.0
                it[Catches.locationId] = locId
                it[Catches.createdAt] = now
            }
        }
        val (top, mine) = svc.leaderboard(t, uid)
        assertEquals(1, top.size)
        assertEquals(1.0, top.single().value)
        assertEquals(null, top[0].fish)
        assertEquals(null, mine?.fish)
    }

    @Test
    fun leaderboardCountAggregatesCatches() {
        val env = testEnv("testdb5")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        val tid = svc.createTournament(
            nameRu = "Счёт",
            nameEn = "Count",
            start = now.minusSeconds(60),
            end = now.plusSeconds(60),
            fish = null,
            location = null,
            metric = "count",
            prizePlaces = 1,
            prizes = "[]",
        )
        val t = svc.getTournament(tid)!!
        val uid = transaction {
            Users.insertAndGetId {
                it[tgId] = 1L
                it[level] = 1
                it[xp] = 0
                it[createdAt] = now
            }.value
        }
        val locId = transaction { Locations.select { Locations.name eq "Пруд" }.single()[Locations.id].value }
        val (emptyBoard, noResult) = svc.leaderboard(t, uid)
        assertEquals(0, emptyBoard.size)
        assertEquals(null, noResult)
        val fishIds = transaction {
            listOf("Плотва", "Карась", "Плотва").map { name ->
                Fish.select { Fish.name eq name }.single()[Fish.id].value
            }
        }
        fishIds.forEachIndexed { idx, fishId ->
            transaction {
                Catches.insert {
                    it[Catches.userId] = uid
                    it[Catches.fishId] = fishId
                    it[Catches.weight] = 1.0 + idx
                    it[Catches.locationId] = locId
                    it[Catches.createdAt] = now.plusSeconds(idx.toLong())
                }
            }
        }
        val (top, mine) = svc.leaderboard(t, uid)
        assertEquals(1, top.size)
        assertEquals(3.0, top[0].value)
        assertEquals(3.0, mine?.value)
    }

    @Test
    fun leaderboardShowsPrizePlacesPlusMine() {
        val env = testEnv("testdb6")
        DB.init(env)
        val svc = TournamentService()
        val now = Instant.now()
        val tid = svc.createTournament(
            nameRu = "Рейтинг",
            nameEn = "Ranks",
            start = now.minusSeconds(60),
            end = now.plusSeconds(60),
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 3,
            prizes = "[]",
        )
        val t = svc.getTournament(tid)!!
        val locId = transaction { Locations.select { Locations.name eq "Пруд" }.single()[Locations.id].value }
        val fishId = transaction { Fish.select { Fish.name eq "Плотва" }.single()[Fish.id].value }
        val uids = (1L..4L).map { tg ->
            transaction {
                Users.insertAndGetId {
                    it[Users.tgId] = tg
                    it[level] = 1
                    it[xp] = 0
                    it[createdAt] = now
                }.value
            }
        }
        val weights = listOf(10.0, 9.0, 8.0, 7.0)
        uids.forEachIndexed { idx, uid ->
            transaction {
                Catches.insert {
                    it[Catches.userId] = uid
                    it[Catches.fishId] = fishId
                    it[Catches.weight] = weights[idx]
                    it[Catches.locationId] = locId
                    it[Catches.createdAt] = now
                }
            }
        }
        val (top4, mine4) = svc.leaderboard(t, uids[3], t.prizePlaces)
        assertEquals(3, top4.size)
        assertEquals(4, mine4?.rank)
        assertEquals(false, top4.any { it.userId == uids[3] })

        val (top2, mine2) = svc.leaderboard(t, uids[1], t.prizePlaces)
        assertEquals(3, top2.size)
        assertEquals(2, mine2?.rank)
        assertEquals(true, top2.any { it.userId == uids[1] })
    }

    @Test
    fun distributePrizesStoresRanksForPendingPrizeReads() {
        val env = testEnv("testdb-prize-ranks")
        DB.init(env)
        val svc = TournamentService()
        val start = Instant.parse("2026-05-01T10:00:00Z")
        val end = start.plusSeconds(60)
        val tournamentId = svc.createTournament(
            nameRu = "Призы",
            nameEn = "Prizes",
            start = start,
            end = end,
            fish = null,
            location = null,
            metric = "largest",
            prizePlaces = 2,
            prizes = """[{"pack":"coins","qty":100,"coins":100},{"pack":"coins","qty":50,"coins":50}]""",
        )
        val locId = transaction { Locations.select { Locations.name eq "Пруд" }.single()[Locations.id].value }
        val fishId = transaction { Fish.select { Fish.name eq "Плотва" }.single()[Fish.id].value }
        val uids = listOf(1L, 2L).map { tg ->
            transaction {
                Users.insertAndGetId {
                    it[Users.tgId] = tg
                    it[level] = 1
                    it[xp] = 0
                    it[createdAt] = start
                }.value
            }
        }
        val weights = listOf(10.0, 20.0)
        uids.forEachIndexed { idx, uid ->
            transaction {
                Catches.insert {
                    it[Catches.userId] = uid
                    it[Catches.fishId] = fishId
                    it[Catches.weight] = weights[idx]
                    it[Catches.locationId] = locId
                    it[Catches.createdAt] = start.plusSeconds(idx.toLong())
                }
            }
        }

        svc.distributePrizes(end.plusSeconds(1))

        val ranks = transaction {
            UserPrizes
                .select { UserPrizes.tournamentId eq tournamentId }
                .associate { row -> row[UserPrizes.userId].value to row[UserPrizes.rank] }
        }
        assertEquals(1, ranks[uids[1]])
        assertEquals(2, ranks[uids[0]])
        assertEquals(1, svc.pendingPrizes(uids[1]).single().rank)
    }
}
