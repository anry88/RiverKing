package db

import app.Env
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.javatime.date
import org.jetbrains.exposed.sql.javatime.timestamp
import util.CoinCalculator
import util.sanitizeName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.jetbrains.exposed.sql.SortOrder

object DB {
    @Volatile
    var baitCatalogEnabled = false
        private set

    @Volatile
    var baitFishingEnabled = false
        private set
    @Volatile
    var baitTesterIds: Set<Long>? = null
        private set
    @Volatile
    var hasBaitSchema = false
        private set

    private var dataSource: HikariDataSource? = null

    @Synchronized
    fun init(env: Env) {
        close()
        val isSqlite = isSqliteUrl(env.dbUrl)
        val maxPoolSize = if (isSqlite) 1 else env.dbMaxPoolSize.coerceAtLeast(1)
        val minIdle = if (isSqlite) 0 else env.dbMinIdle.coerceIn(0, maxPoolSize)
        val dispatcherThreads = if (isSqlite) 1 else env.dbDispatcherThreads.coerceAtMost(maxPoolSize)
        DbExecution.configure(dispatcherThreads)
        val databaseConfig = if (isSqlite) {
            DatabaseConfig {
                defaultRepetitionAttempts = 10
                defaultMinRepetitionDelay = 50
                defaultMaxRepetitionDelay = 1000
            }
        } else {
            DatabaseConfig {}
        }

        val hikariConfig = HikariConfig().apply {
            poolName = "RiverKingDbPool"
            jdbcUrl = env.dbUrl
            driverClassName = jdbcDriver(env.dbUrl)
            if (!isSqlite) {
                username = env.dbUser
                password = env.dbPass
            }
            maximumPoolSize = maxPoolSize
            minimumIdle = minIdle
            connectionTimeout = env.dbConnectionTimeoutMs
            idleTimeout = env.dbIdleTimeoutMs
            maxLifetime = env.dbMaxLifetimeMs
            validationTimeout = env.dbConnectionTimeoutMs.coerceAtMost(5000L)
            if (env.dbLeakDetectionThresholdMs > 0) {
                leakDetectionThreshold = env.dbLeakDetectionThresholdMs
            }
            if (isSqlite) {
                connectionInitSql = "PRAGMA busy_timeout=10000"
            }
        }
        val pooledDataSource = HikariDataSource(hikariConfig)
        dataSource = pooledDataSource

        // SQLite stays supported for local/test restores; production Docker can use PostgreSQL.
        Database.connect(
            pooledDataSource,
            setupConnection = { connection ->
                if (isSqlite) {
                    connection.createStatement().use { stmt ->
                        if ((env.baitCatalogEnabled || env.baitFishingEnabled)) stmt.execute("PRAGMA foreign_keys=ON")
                        stmt.execute("PRAGMA journal_mode=WAL")
                        stmt.execute("PRAGMA synchronous=NORMAL")
                        stmt.execute("PRAGMA busy_timeout=10000")
                    }
                }
            },
            databaseConfig = databaseConfig,
        )
        transaction {
            ensureUsersTableAllowsNullableTelegramId(env)
            ensureRodCodeColumn(env)
            SchemaUtils.createMissingTablesAndColumns(
                Users,
                AuthIdentities,
                PasswordCredentials,
                AuthSessions,
                AuthLoginAttempts,
                BrowserSessions,
                AccountLinkSessions,
                TelegramOidcStates,
                Locations,
                Fish,
                Lures,
                Rods,
                InventoryLures,
                InventoryRods,
                Catches,
                PendingCatches,
                DurableFishingCasts,
                LocationFishWeights,
                Payments,
                PaySupportRequests,
                AccountDeletionRequests,
                Tournaments,
                SpecialEvents,
                SpecialEventFish,
                SpecialEventUserProgress,
                SpecialEventClubProgress,
                SpecialEventCatches,
                SpecialEventPrizes,
                SpecialEventRewardRuns,
                UserPrizes,
                RatingPrizes,
                ReferralLinks,
                ReferralRewards,
                ShopDiscounts,
                Achievements,
                AchievementProgress,
                QuestProgress,
                Clubs,
                ClubMembers,
                ClubQuestProgress,
                ClubQuestMemberProgress,
                ClubQuestRewardRecipients,
                ClubWeeklyContributions,
                ClubWeeklySnapshots,
                ClubWeeklyRewards,
                ClubChatMessages,
                SubscriptionNotifications,
            )
            ensurePerformanceIndexes(env)
            migrateFishNames()
            seedFishingCatalog()
            seedAchievements()
            migrateCoins()
            backfillTotalCaughtKg()
            backfillLastSeenAt()
            sanitizeExistingNicknames()
            backfillTelegramIdentities()
            if (env.baitCatalogEnabled || env.baitFishingEnabled) {
                BaitCatalog.install()
            } else if (BaitActiveCasts.exists()) {
                // Pre-upgrade plans can still finish after the feature is switched off.
                SchemaUtils.create(KeepnetCatchCredits)
            }
            if (env.baitTesterIds != null) {
                Locations.update({ Locations.specialEventId.isNull() }) { it[unlockKg] = 0.0 }
            }
            hasBaitSchema = BaitActiveCasts.exists()
        }
        baitTesterIds = env.baitTesterIds
        baitFishingEnabled = env.baitFishingEnabled
        baitCatalogEnabled = (env.baitCatalogEnabled || env.baitFishingEnabled)
    }

    @Synchronized
    fun close() {
        baitTesterIds = null
        baitFishingEnabled = false
        hasBaitSchema = false
        baitCatalogEnabled = false
        TransactionManager.defaultDatabase?.let { TransactionManager.closeAndUnregister(it) }
        dataSource?.close()
        dataSource = null
        DbExecution.close()
    }

    private fun isSqliteUrl(dbUrl: String): Boolean =
        dbUrl.startsWith("jdbc:sqlite:", ignoreCase = true)

    private fun isPostgresUrl(dbUrl: String): Boolean =
        dbUrl.startsWith("jdbc:postgresql:", ignoreCase = true)

    private fun jdbcDriver(dbUrl: String): String =
        when {
            isSqliteUrl(dbUrl) -> "org.sqlite.JDBC"
            isPostgresUrl(dbUrl) -> "org.postgresql.Driver"
            else -> error("Unsupported DATABASE_URL driver: $dbUrl")
        }

    private fun ensurePerformanceIndexes(env: Env) {
        if (!isSqliteUrl(env.dbUrl) && !isPostgresUrl(env.dbUrl)) return
        val tx = TransactionManager.current()
        fun createIndex(name: String, tableName: String, columns: List<String>) {
            tx.exec(
                "CREATE INDEX IF NOT EXISTS $name ON $tableName " +
                    columns.joinToString(prefix = "(", postfix = ")")
            )
        }

        createIndex("Catches_user_created_at", Catches.tableName, listOf("user_id", "created_at"))
        createIndex("Catches_created_at", Catches.tableName, listOf("created_at"))
        createIndex("Catches_location_created_at", Catches.tableName, listOf("location_id", "created_at"))
        createIndex("Catches_fish_created_at", Catches.tableName, listOf("fish_id", "created_at"))
        createIndex("Catches_user_location_created_at", Catches.tableName, listOf("user_id", "location_id", "created_at"))
        createIndex("Catches_user_fish_created_at", Catches.tableName, listOf("user_id", "fish_id", "created_at"))
        createIndex("Catches_user_weight", Catches.tableName, listOf("user_id", "weight"))
        createIndex("AchievementProgress_user_achievement", AchievementProgress.tableName, listOf("user_id", "achievement_id"))
        createIndex("QuestProgress_user_period_start", QuestProgress.tableName, listOf("user_id", "period", "period_start"))
        createIndex("RatingPrizes_prize_date", RatingPrizes.tableName, listOf("prize_date"))
        createIndex("RatingPrizes_user_claimed", RatingPrizes.tableName, listOf("user_id", "claimed"))
        createIndex("UserPrizes_user", UserPrizes.tableName, listOf("user_id"))
        createIndex("UserPrizes_user_claimed", UserPrizes.tableName, listOf("user_id", "claimed"))
        createIndex("UserPrizes_tournament", UserPrizes.tableName, listOf("tournament_id"))
        createIndex("SpecialEventCatches_event_progress", SpecialEventCatches.tableName, listOf("event_id", "progress_id"))
        createIndex("SpecialEventCatches_event_user", SpecialEventCatches.tableName, listOf("event_id", "user_id"))
        createIndex("SpecialEventPrizes_event", SpecialEventPrizes.tableName, listOf("event_id"))
        createIndex("SpecialEventPrizes_user_claimed", SpecialEventPrizes.tableName, listOf("user_id", "claimed"))
        createIndex("SpecialEventPrizes_user_event", SpecialEventPrizes.tableName, listOf("user_id", "event_id"))
        createIndex(
            "SpecialEventUserProgress_event_club_user_active",
            SpecialEventUserProgress.tableName,
            listOf("event_id", "club_id", "user_id", "active"),
        )
        createIndex(
            "SpecialEventUserProgress_user_event_active",
            SpecialEventUserProgress.tableName,
            listOf("user_id", "event_id", "active"),
        )
        createIndex("ClubChatMessages_club_id", ClubChatMessages.tableName, listOf("club_id", "id"))
        createIndex("ClubWeeklyRewards_club_week", ClubWeeklyRewards.tableName, listOf("club_id", "week_start"))
        createIndex("ClubWeeklyRewards_user_claimed", ClubWeeklyRewards.tableName, listOf("user_id", "claimed"))
        createIndex("Payments_user_refunded_created_at", Payments.tableName, listOf("user_id", "refunded", "created_at"))
        createIndex("Payments_provider_charge_refunded", Payments.tableName, listOf("provider_charge_id", "refunded"))
        createIndex("Payments_telegram_charge_refunded", Payments.tableName, listOf("telegram_charge_id", "refunded"))
        createIndex("ReferralLinks_user", ReferralLinks.tableName, listOf("user_id"))
        createIndex("ReferralRewards_user_claimed", ReferralRewards.tableName, listOf("user_id", "claimed"))
        createIndex("Users_referred_by", Users.tableName, listOf("referred_by"))
        createIndex("AuthSessions_user", AuthSessions.tableName, listOf("user_id"))
        createIndex("AuthLoginAttempts_lookup", AuthLoginAttempts.tableName, listOf("scope", "subject_hash", "attempted_at"))
        createIndex("AuthLoginAttempts_time", AuthLoginAttempts.tableName, listOf("attempted_at"))
        createIndex("BrowserSessions_user", BrowserSessions.tableName, listOf("user_id", "revoked_at"))
        createIndex("AccountLinkSessions_requester_user", AccountLinkSessions.tableName, listOf("requester_user_id"))
        createIndex("AccountLinkSessions_resolved_user", AccountLinkSessions.tableName, listOf("resolved_user_id"))
        createIndex("AccountLinkSessions_telegram_user", AccountLinkSessions.tableName, listOf("telegram_user_id"))
    }

    private fun ensureUsersTableAllowsNullableTelegramId(env: Env) {
        if (!env.dbUrl.startsWith("jdbc:sqlite:", ignoreCase = true)) return
        val tx = TransactionManager.current()
        val jdbc = tx.connection.connection as java.sql.Connection
        val tableName = Users.tableName
        val usersExists = jdbc.createStatement().use { stmt ->
            stmt.executeQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND lower(name)=lower('$tableName')"
            ).use { rs -> rs.next() }
        }
        if (!usersExists) return

        val requiresMigration = jdbc.createStatement().use { stmt ->
            stmt.executeQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND lower(name)=lower('$tableName')"
            ).use { rs ->
                val createSql = if (rs.next()) rs.getString("sql").orEmpty() else ""
                Regex("""\btg_id\b[^,]*\bnot null\b""", RegexOption.IGNORE_CASE).containsMatchIn(createSql)
            }
        }
        if (!requiresMigration) return

        jdbc.createStatement().use { stmt ->
            stmt.execute("PRAGMA foreign_keys=OFF")
            stmt.execute(
                """
                CREATE TABLE users_new (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    tg_id BIGINT,
                    first_name VARCHAR(100),
                    last_name VARCHAR(100),
                    username VARCHAR(100),
                    nickname VARCHAR(100),
                    language VARCHAR(10) NOT NULL DEFAULT 'en',
                    level INTEGER NOT NULL,
                    xp INTEGER NOT NULL,
                    coins BIGINT NOT NULL DEFAULT 0,
                    created_at TIMESTAMP NOT NULL,
                    last_seen_at TIMESTAMP,
                    last_daily_at TIMESTAMP,
                    daily_streak INTEGER NOT NULL DEFAULT 0,
                    current_location_id BIGINT REFERENCES ${Locations.tableName}(id),
                    current_event_id BIGINT REFERENCES ${SpecialEvents.tableName}(id),
                    current_lure_id BIGINT REFERENCES ${Lures.tableName}(id),
                    current_rod_id BIGINT REFERENCES ${Rods.tableName}(id),
                    cast_lure_id BIGINT REFERENCES ${Lures.tableName}(id),
                    is_casting BOOLEAN NOT NULL DEFAULT 0,
                    last_cast_at TIMESTAMP,
                    auto_fish_until TIMESTAMP,
                    referred_by BIGINT REFERENCES $tableName(id),
                    can_receive_notifications BOOLEAN NOT NULL DEFAULT 1
                )
                """.trimIndent()
            )
            stmt.execute(
                """
                INSERT INTO users_new (
                    id,
                    tg_id,
                    first_name,
                    last_name,
                    username,
                    nickname,
                    language,
                    level,
                    xp,
                    coins,
                    created_at,
                    last_seen_at,
                    last_daily_at,
                    daily_streak,
                    current_location_id,
                    current_event_id,
                    current_lure_id,
                    current_rod_id,
                    cast_lure_id,
                    is_casting,
                    last_cast_at,
                    auto_fish_until,
                    referred_by,
                    can_receive_notifications
                )
                SELECT
                    id,
                    tg_id,
                    first_name,
                    last_name,
                    username,
                    nickname,
                    language,
                    level,
                    xp,
                    coins,
                    created_at,
                    last_seen_at,
                    last_daily_at,
                    daily_streak,
                    current_location_id,
                    NULL,
                    current_lure_id,
                    current_rod_id,
                    cast_lure_id,
                    is_casting,
                    last_cast_at,
                    auto_fish_until,
                    referred_by,
                    can_receive_notifications
                FROM $tableName
                """.trimIndent()
            )
            stmt.execute("DROP TABLE $tableName")
            stmt.execute("ALTER TABLE users_new RENAME TO $tableName")
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS users_tg_id_unique ON $tableName(tg_id)")
            stmt.execute("PRAGMA foreign_keys=ON")
        }
    }

    private fun backfillTotalCaughtKg() {
        TransactionManager.current().exec(
            """
            UPDATE ${Users.tableName}
            SET total_caught_kg = COALESCE((
                SELECT SUM(weight)
                FROM ${Catches.tableName}
                WHERE ${Catches.tableName}.user_id = ${Users.tableName}.id
            ), 0)
            WHERE total_caught_kg = 0
              AND EXISTS (
                SELECT 1
                FROM ${Catches.tableName}
                WHERE ${Catches.tableName}.user_id = ${Users.tableName}.id
              )
            """.trimIndent()
        )
    }

    private fun sanitizeExistingNicknames() {
        Users
            .slice(Users.id, Users.nickname)
            .select { Users.nickname.isNotNull() }
            .forEach { row ->
                val userId = row[Users.id].value
                val nickname = row[Users.nickname] ?: return@forEach
                val sanitized = sanitizeName(nickname).replace('\n', ' ').trim()
                if (sanitized != nickname) {
                    Users.update({ Users.id eq userId }) { it[Users.nickname] = sanitized }
                }
            }
    }

    private fun backfillTelegramIdentities() {
        val existing = AuthIdentities
            .slice(AuthIdentities.provider, AuthIdentities.subject)
            .select { AuthIdentities.provider eq "telegram" }
            .associate { it[AuthIdentities.subject] to true }

        Users
            .slice(Users.id, Users.tgId)
            .select { Users.tgId.isNotNull() }
            .forEach { row ->
                val subject = row[Users.tgId]?.toString() ?: return@forEach
                if (existing[subject] == true) return@forEach
                AuthIdentities.insert {
                    it[userId] = row[Users.id]
                    it[provider] = "telegram"
                    it[AuthIdentities.subject] = subject
                    it[email] = null
                    it[emailVerified] = false
                    it[createdAt] = Instant.now()
                    it[lastLoginAt] = Instant.now()
                }
            }
    }

    private fun backfillLastSeenAt() {
        Users
            .slice(Users.id, Users.createdAt)
            .select { Users.lastSeenAt.isNull() }
            .forEach { row ->
                val userId = row[Users.id].value
                val createdAt = row[Users.createdAt]
                Users.update({ Users.id eq userId }) {
                    it[Users.lastSeenAt] = createdAt
                }
            }
    }

    private fun ensureRodCodeColumn(env: Env) {
        if (!env.dbUrl.startsWith("jdbc:sqlite:", ignoreCase = true)) return
        val tx = TransactionManager.current()
        val jdbc = tx.connection.connection as java.sql.Connection
        val tableName = Rods.tableName
        val rodsExists = jdbc.createStatement().use { stmt ->
            stmt.executeQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND lower(name)=lower('$tableName')"
            ).use { rs -> rs.next() }
        }
        if (!rodsExists) return

        val hasCode = jdbc.createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info($tableName)").use { rs ->
                var found = false
                while (rs.next()) {
                    if (rs.getString("name").equals("code", ignoreCase = true)) {
                        found = true
                        break
                    }
                }
                found
            }
        }
        if (hasCode) return

        // Add the column without NOT NULL constraint to avoid SQLite migration failures.
        jdbc.createStatement().use { stmt ->
            stmt.execute("ALTER TABLE $tableName ADD COLUMN code VARCHAR(50)")
        }

        val predefined = mapOf(
            "Искра" to "spark",
            "Роса" to "dew",
            "Поток" to "stream",
            "Глубь" to "abyss",
            "Шторм" to "storm",
        )

        predefined.forEach { (name, code) ->
            Rods.update({ Rods.name eq name }) { it[Rods.code] = code }
        }

        Rods.slice(Rods.id).select { Rods.code.isNull() }.forEach { row ->
            val id = row[Rods.id].value
            Rods.update({ Rods.id eq id }) { it[Rods.code] = "rod_$id" }
        }

        tx.exec("CREATE UNIQUE INDEX IF NOT EXISTS ${tableName}_code_unique ON $tableName(code)")
    }

    private fun renameFish(oldName: String, newName: String) {
        val oldRow = Fish.select { Fish.name eq oldName }.singleOrNull() ?: return
        val oldId = oldRow[Fish.id].value
        val existingNew = Fish.select { Fish.name eq newName }.singleOrNull()
        if (existingNew == null) {
            Fish.update({ Fish.id eq oldId }) { it[Fish.name] = newName }
        } else {
            val newId = existingNew[Fish.id].value
            Catches.update({ Catches.fishId eq oldId }) { it[Catches.fishId] = newId }
            PendingCatches.update({ PendingCatches.fishId eq oldId }) { it[PendingCatches.fishId] = newId }
            LocationFishWeights.update({ LocationFishWeights.fishId eq oldId }) { it[LocationFishWeights.fishId] = newId }
            Fish.deleteWhere { Fish.id eq oldId }
        }
    }

    private fun migrateFishNames() {
        val renames = mapOf(
            "Сом" to "Сом европейский",
            "Осётр" to "Осётр европейский",
            "Сиг" to "Сиг обыкновенный",
            "Белый амур" to "Амур белый",
            "Чёрный амур" to "Амур чёрный",
            "Амурская щука" to "Щука амурская",
            "Дунайский лосось" to "Лосось дунайский",
            "Кефаль" to "Кефаль-лобан",
            "Пятнистая кефаль" to "Кефаль пятнистая",
            "Камбала" to "Камбала морская",
            "Морская форель" to "Форель морская",
            "Тамбаки" to "Паку бурый",
            "Прохилодус" to "Прохилодус красноштриховый",
            "Анциструс" to "Анциструс обыкновенный",
            "Отоцинклюс" to "Отоцинклюс широкополосый",
            "Неоновая тетра" to "Тетра неоновая",
            "Кардинальная тетра" to "Тетра кардинальная",
            "Тернеция" to "Тернеция чёрная",
            "Скалярия" to "Скалярия обыкновенная",
            "Нанностомус" to "Нанностомус трифасциатус",
            "Оскар" to "Астронотус глазчатый",
            "Дискус" to "Дискус обыкновенный",
            "Анчоус" to "Анчоус европейский",
            "Бычок" to "Бычок-кругляк",
            "Бычок мангровый" to "Бычок-пчёлка",
            "Мангровый луциан" to "Луциан мангровый",
            "Морской сом" to "Сом морской",
            "Морской сарган" to "Сарган морской",
            "Голубой каранкс" to "Каранкс голубой",
            "Императорский ангел" to "Ангел императорский",
            "Голубой хирург" to "Хирург голубой",
            "Нитеносная бабочка" to "Бабочка нитеносная",
            "Синяя хризиптера" to "Хризиптера синяя",
            "Золотистый сиган" to "Сиган золотистый",
            "Большая барракуда" to "Барракуда большая",
            "Гигантский каранкс" to "Каранкс гигантский",
            "Испанская скумбрия" to "Скумбрия испанская",
            "Коралловая форель" to "Группер коралловый",
            "Форель коралловая" to "Группер коралловый",
            "Электрический угорь" to "Угорь электрический",
            "Краснохвостый сом" to "Сом краснохвостый",
            "Цихлида щучья" to "Щучья цихлида",
            "Окунь павлиний" to "Павлиний окунь",
            "Рыба молочная" to "Молочная рыба",
            "Король сельдяной" to "Сельдяной король",
            "Рыба летучая" to "Летучая рыба",
            "Чёрный снук" to "Снук чёрный",
            "Ацестринх" to "Бикуда",
            "Трайра" to "Аймара",
        )

        renames.forEach { (oldName, newName) -> renameFish(oldName, newName) }
    }

    // The offline cutover needs new waters and fish before binding the bait catalog.
    // On a restored database, only add missing entries and leave player state alone.
    internal fun seedFishingCatalog(missingOnly: Boolean = false) {
        fun upsertLocation(name: String, unlock: Double, mult: Double): Long {
            val row = Locations.select { (Locations.name eq name) and Locations.specialEventId.isNull() }.singleOrNull()
            if (missingOnly && row != null) return row[Locations.id].value
            return if (row == null) {
                Locations.insertAndGetId {
                    it[Locations.name] = name
                    it[unlockKg] = unlock
                    it[sizeMultiplier] = mult
                }.value
            } else {
                val id = row[Locations.id].value
                Locations.update({ Locations.id eq id }) {
                    it[unlockKg] = unlock
                    it[sizeMultiplier] = mult
                }
                id
            }
        }

        fun upsertFish(n: String, r: String, mean: Double, vari: Double, pred: Boolean, water: String): Long {
            val row = Fish.select { Fish.name eq n }.singleOrNull()
            if (missingOnly && row != null) return row[Fish.id].value
            return if (row == null) {
                Fish.insertAndGetId {
                    it[name] = n
                    it[rarity] = r
                    it[meanKg] = mean
                    it[varKg] = vari
                    it[Fish.predator] = pred
                    it[Fish.water] = water
                }.value
            } else {
                val id = row[Fish.id].value
                Fish.update({ Fish.id eq id }) {
                    it[rarity] = r
                    it[meanKg] = mean
                    it[varKg] = vari
                    it[Fish.predator] = pred
                    it[Fish.water] = water
                }
                id
            }
        }

        fun setLFWeight(loc: Long, fish: Long, w: Double) {
            val existing = LocationFishWeights
                .select { (LocationFishWeights.locationId eq loc) and (LocationFishWeights.fishId eq fish) }
                .singleOrNull()
            if (existing == null) {
                LocationFishWeights.insert {
                    it[locationId] = loc; it[fishId] = fish; it[weight] = w
                }
            } else {
                if (missingOnly) return
                LocationFishWeights.update({
                    (LocationFishWeights.locationId eq loc) and (LocationFishWeights.fishId eq fish)
                }) { it[weight] = w }
            }
        }

        fun upsertLure(name: String, predator: Boolean, water: String, rarityBonus: Double = 0.0): Long {
            val row = Lures.select { Lures.name eq name }.singleOrNull()
            return if (row == null) {
                Lures.insertAndGetId {
                    it[Lures.name] = name
                    it[priceStars] = null
                    it[modsJson] = "{}"
                    it[Lures.predator] = predator
                    it[Lures.water] = water
                    it[Lures.rarityBonus] = rarityBonus
                }.value
            } else {
                val id = row[Lures.id].value
                Lures.update({ Lures.id eq id }) {
                    it[Lures.predator] = predator
                    it[Lures.water] = water
                    it[Lures.rarityBonus] = rarityBonus
                }
                id
            }
        }

        fun upsertRod(
            code: String,
            name: String,
            unlock: Double,
            bonusWater: String? = null,
            bonusPredator: Boolean? = null,
            priceStars: Int? = null,
        ): Long {
            val row = Rods.select { Rods.code eq code }.singleOrNull()
                ?: Rods.select { Rods.name eq name }.singleOrNull()
            return if (row == null) {
                Rods.insertAndGetId {
                    it[Rods.code] = code
                    it[Rods.name] = name
                    it[Rods.priceStars] = priceStars
                    it[modsJson] = "{}"
                    it[unlockKg] = unlock
                    it[Rods.bonusWater] = bonusWater
                    it[Rods.bonusPredator] = bonusPredator
                }.value
            } else {
                val id = row[Rods.id].value
                Rods.update({ Rods.id eq id }) {
                    it[Rods.code] = code
                    it[Rods.name] = name
                    it[unlockKg] = unlock
                    it[Rods.bonusWater] = bonusWater
                    it[Rods.bonusPredator] = bonusPredator
                    it[Rods.priceStars] = priceStars
                }
                id
            }
        }


        // --- Locations (rebalance unlockKg & sizeMultiplier) ---
        val pond        = upsertLocation("Пруд",            0.0,   1.0)
        val swamp       = upsertLocation("Болото",          5.0,   1.15)
        val river       = upsertLocation("Река",            20.0,  1.4)
        val lake        = upsertLocation("Озеро",           80.0,  1.8)
        val reservoir   = upsertLocation("Водохранилище",   180.0, 2.1)
        val mtnRiver    = upsertLocation("Горная река",     300.0, 2.3)
        val delta       = upsertLocation("Дельта реки",     450.0, 2.5)
        val coast       = upsertLocation("Прибрежье моря",  650.0, 2.8)
        val amazon      = upsertLocation("Русло Амазонки",  900.0,  3.0)
        val igapo       = upsertLocation("Игапо, затопленный лес",  1100.0, 3.05)
        val mangrove    = upsertLocation("Мангровые заросли",       1500.0, 3.1)
        val coralFlats  = upsertLocation("Коралловые отмели",       2000.0, 3.2)
        val fjord       = upsertLocation("Фьорд",           2600.0, 3.4)
        val openOcean   = upsertLocation("Открытый океан",  5000.0, 4.2)
        // Append to preserve existing IDs. Display order follows unlockKg.
        val lotusLake   = upsertLocation("Озеро лотосов", 130.0, 1.95)

        // November 2026 South America event fish; regular location pools are unchanged.
        upsertFish("Куримбата", "common", 1.2, 0.5, false, "fresh")
        upsertFish("Пирапутанга", "uncommon", 1.0, 0.4, false, "fresh")
        upsertFish("Пиавусу", "rare", 3.0, 1.0, false, "fresh")
        upsertFish("Качара", "epic", 8.0, 3.0, true, "fresh")
        upsertFish("Скат Фалькнера", "mythic", 8.0, 3.0, true, "fresh")
        upsertFish("Дорадо золотой", "legendary", 10.0, 4.0, true, "fresh")
        upsertFish("Пинтадо", "legendary", 25.0, 10.0, true, "fresh")
        upsertFish("Чёрный фантом", "common", 0.004, 0.002, false, "fresh")
        upsertFish("Журупока", "epic", 3.0, 1.2, true, "fresh")
        upsertFish("Пальмито", "epic", 4.0, 1.5, true, "fresh")
        upsertFish("Барбадо", "mythic", 12.0, 5.0, true, "fresh")
        upsertFish("Пати", "mythic", 18.0, 7.0, true, "fresh")
        upsertFish("Жау", "legendary", 35.0, 15.0, true, "fresh")

        // --- Fish: common пресные мирные---
        val fCommonPeaceFreshPlotva  = upsertFish("Плотва", "common", 0.2, 0.05, false, "fresh")
        val fCommonPeaceFreshKaras  = upsertFish("Карась", "common", 0.3, 0.1, false, "fresh")
        val fCommonPeaceFreshUkleyka  = upsertFish("Уклейка", "common", 0.05, 0.02, false, "fresh")
        val fCommonPeaceFreshPeskar  = upsertFish("Пескарь", "common", 0.07, 0.03, false, "fresh")
        val fCommonPeaceFreshGustera = upsertFish("Густера", "common", 0.35, 0.12, false, "fresh")
        val fCommonPeaceFreshKrasnoperka = upsertFish("Краснопёрка", "common", 0.15, 0.05, false, "fresh")
        val fCommonPeaceFreshElets = upsertFish("Елец", "common", 0.12, 0.05, false, "fresh")
        val fCommonPeaceFreshVerhoplavka  = upsertFish("Верхоплавка", "common", 0.01, 0.005, false, "fresh")
        val fCommonPeaceFreshGolyan = upsertFish("Гольян", "common", 0.02, 0.01, false, "fresh")
        val fCommonPeaceFreshProhilodus = upsertFish("Прохилодус красноштриховый", "common", 1.5, 0.7, false, "fresh")
        val fCommonPeaceFreshOtocinklyus = upsertFish("Отоцинклюс широкополосый", "common", 0.01, 0.005, false, "fresh")
        val fCommonPeaceFreshNeonTetra = upsertFish("Тетра неоновая", "common", 0.003, 0.0015, false, "fresh")
        val fCommonPeaceFreshCardinalTetra   = upsertFish("Тетра кардинальная", "common", 0.003, 0.0015, false, "fresh")
        val fCommonPeaceFreshNannostomus  = upsertFish("Нанностомус трифасциатус", "common", 0.004, 0.002, false, "fresh")
        val fCommonPeaceFreshVyun   = upsertFish("Вьюн",   "common",   0.12, 0.05, false, "fresh")
        val fCommonPeaceFreshVobla  = upsertFish("Вобла",  "common",   0.35, 0.15, false, "fresh")
        val fCommonPeaceFreshTetraRodostomus = upsertFish("Тетра родостомус", "common", 0.0035, 0.0015, false, "fresh")
        val fCommonPeaceFreshKarnegiellaMermer = upsertFish("Карнегиелла мраморная", "common", 0.0040, 0.0020, false, "fresh")
        val fCommonPeaceFreshLemonTetra = upsertFish("Тетра лимонная", "common", 0.0040, 0.0020, false, "fresh")
        val fCommonPeaceFreshBlackNeon = upsertFish("Тетра чёрный неон", "common", 0.0035, 0.0015, false, "fresh")
        val fCommonPeaceFreshPenguinTetra = upsertFish("Тетра пингвин", "common", 0.0050, 0.0025, false, "fresh")
        val fCommonPeaceFreshEmberTetra = upsertFish("Тетра огненная", "common", 0.0025, 0.0012, false, "fresh")
        val fCommonPeaceFreshNannostomusMargin = upsertFish("Нанностомус маргинатус", "common", 0.0030, 0.0015, false, "fresh")

        // --- Fish: common пресные хищные---
        val fCommonPredatorFreshOkun  = upsertFish("Окунь", "common", 0.25, 0.07, true, "fresh")
        val fCommonPredatorFreshRotan  = upsertFish("Ротан", "common", 0.15, 0.05, true, "fresh")
        val fCommonPredatorFreshErsch  = upsertFish("Ёрш", "common", 0.08, 0.03, true, "fresh")
        val fZheltyySomik = upsertFish("Жёлтый сомик", "common", 0.25, 0.10, true, "fresh")
        val fCommonPredatorFreshBersh = upsertFish("Берш", "common", 1.1, 0.5, true, "fresh")
        val fCommonPredatorFreshMecherotCommon = upsertFish("Мечерот обыкновенный", "common", 0.35, 0.15, true, "fresh")
        val fCommonPredatorFreshTatia = upsertFish("Татия леопардовая", "common", 0.08, 0.03, true, "fresh")
        val fCommonPredatorFreshMesonauta = upsertFish("Цихлазома мезонаута","common", 0.25, 0.12, true, "fresh")

        // --- Fish: uncommon пресные мирные---
        val fUncommonPeaceFreshLin  = upsertFish("Линь", "uncommon", 0.7, 0.3, false, "fresh")
        val fUncommonPeaceFreshChehon  = upsertFish("Чехонь", "uncommon", 0.4, 0.15, false, "fresh")
        val fUncommonPeaceFreshSig  = upsertFish("Сиг обыкновенный", "uncommon", 1.2, 0.5, false, "fresh")
        val fUncommonPeaceFreshLesch  = upsertFish("Лещ", "uncommon", 0.8, 0.2, false, "fresh")
        val fUncommonPeaceFreshPacuBlack = upsertFish("Паку чёрный", "uncommon", 6.0, 3.0, false, "fresh")
        val fUncommonPeaceFreshAncistrus = upsertFish("Анциструс обыкновенный", "uncommon", 0.10, 0.05, false, "fresh")
        val fUncommonPeaceFreshTernecia = upsertFish("Тернеция чёрная", "uncommon", 0.02, 0.01, false, "fresh")
        val fUncommonPeaceFreshScalaria = upsertFish("Скалярия обыкновенная", "uncommon", 0.15, 0.08, false, "fresh")
        val fUncommonPeaceFreshAgassisa  = upsertFish("Апистограмма Агассиза", "uncommon", 0.05, 0.02, false, "fresh")
        val fUncommonPeaceFreshCoridorusPanda  = upsertFish("Коридорас панда", "uncommon", 0.05, 0.02, false, "fresh")
        val fUncommonPeaceFreshPelyad = upsertFish("Пелядь", "uncommon", 1.3,  0.6,  false, "fresh")
        val fUncommonPeaceFreshMetynnis = upsertFish("Метиннис серебристый", "uncommon", 0.60, 0.30, false, "fresh")
        val fUncommonPeaceFreshCorySterbai= upsertFish("Коридорас Штерба", "uncommon", 0.070, 0.030, false, "fresh")
        val fUncommonPeaceFreshTarakatum = upsertFish("Торакатум", "uncommon", 0.25, 0.12, false, "fresh")
        val fUncommonPeaceFreshLeporinus = upsertFish("Лепоринус полосатый", "uncommon", 0.80, 0.40, false, "fresh")

        // --- Fish: uncommon пресные хищные---
        val fUncommonPredatorFreshNalim  = upsertFish("Налим", "uncommon", 1.5, 0.8, true, "fresh")
        val fUncommonPredatorFreshGolavl  = upsertFish("Голавль", "uncommon", 0.8, 0.4, true, "fresh")
        val fUncommonPredatorFreshYaz = upsertFish("Язь", "uncommon", 1.20, 0.50, true, "fresh")
        val fAmurskiySom = upsertFish("Амурский сом", "uncommon", 2.0, 0.9, true, "fresh")
        val fUncommonPredatorFreshPiranhaRed = upsertFish("Пиранья краснобрюхая", "uncommon", 0.8, 0.4, true, "fresh")
        val fUncommonPredatorFreshGymnotus = upsertFish("Гимнотус угревидный", "uncommon", 0.30, 0.15, true, "fresh")
        val fUncommonPredatorFreshPimelodus = upsertFish("Пимелодус пятнистый", "uncommon", 0.20, 0.10, true, "fresh")
        val fUncommonPredatorFreshSeverum = upsertFish("Цихлазома северум", "uncommon", 0.60, 0.25, true, "fresh")

        // --- Fish: rare пресные мирные---
        val fRarePeaceFreshTolstolobik  = upsertFish("Толстолобик", "rare", 4.0, 2.0, false, "fresh")
        val fRarePeaceFreshWhiteAmur  = upsertFish("Амур белый", "rare", 3.5, 1.5, false, "fresh")
        val fRarePeaceFreshKarp = upsertFish("Карп", "rare", 2.5, 1.0, false, "fresh")
        val fRarePeaceFreshRamiresi    = upsertFish("Рамирези", "rare", 0.05, 0.02, false, "fresh")
        val fRarePeaceFreshOmul    = upsertFish("Омуль арктический",   "rare",     1.2,  0.5,  false, "fresh")
        val fRarePeaceFreshMuksun  = upsertFish("Муксун",  "rare",     2.2,  1.0,  false, "fresh")
        val fRarePeaceFreshPterigopliht = upsertFish("Птеригоплихт парчовый", "rare", 4.0, 2.0, false, "fresh")
        val fRarePeaceFreshRedPacu = upsertFish("Паку краснобрюхий", "rare", 8.0, 4.0, false, "fresh")

        // --- Fish: rare пресные хищные---
        val fRarePredatorFreshSudak  = upsertFish("Судак", "rare", 2.0, 1.0, true, "fresh")
        val fRarePredatorFreshHarius  = upsertFish("Хариус", "rare", 0.6, 0.25, true, "fresh")
        val fRarePredatorFreshForelStream  = upsertFish("Форель ручьевая", "rare", 1.2, 0.6, true, "fresh")
        val fRarePredatorFreshZhereh  = upsertFish("Жерех", "rare", 2.0, 1.0, true, "fresh")
        val fAuha = upsertFish("Ауха", "rare", 1.4, 0.6, true, "fresh")
        val fRarePredatorFreshSchuka = upsertFish("Щука", "rare", 3.0, 1.2, true, "fresh")
        val fRarePredatorFreshBicuda = upsertFish("Бикуда", "rare", 1.0, 0.5, true, "fresh")
        val fRarePredatorFreshOscar  = upsertFish("Астронотус глазчатый", "rare", 1.5, 0.7, true, "fresh")
        val fRarePredatorFreshPiranhaBlack = upsertFish("Пиранья чёрная", "rare", 1.3, 0.6, true, "fresh")
        val fRarePredatorFreshSchuchyaCihlida = upsertFish("Щучья цихлида", "rare", 0.9, 0.4, true, "fresh")
        val fRarePredatorFreshLeafFish = upsertFish("Рыба-лист амазонская", "rare", 0.06, 0.03, true, "fresh")
        val fRarePredatorFreshMecherotPyatnistiy = upsertFish("Мечерот пятнистый", "rare", 1.4, 0.6, true, "fresh")

        // --- Fish: epic пресные мирные---
        val fEpicPeaceFreshSterlyad= upsertFish("Стерлядь", "epic", 3.0, 1.2, false, "fresh")
        val fKitayskiyChukuchan = upsertFish("Китайский чукучан", "epic", 3.0, 1.2, false, "fresh")
        val fEpicPeaceFreshPacuBrown = upsertFish("Паку бурый", "epic", 12.0, 6.0, false, "fresh")
        val fEpicPeaceFreshDiscus = upsertFish("Дискус обыкновенный", "epic", 0.20, 0.10, false, "fresh")
        val fEpicPeaceFreshAltum = upsertFish("Скалярия альтум", "epic", 0.35, 0.15, false, "fresh")

        // --- Fish: epic пресные хищные---
        val fEpicPredatorFreshEelEuropean = upsertFish("Угорь европейский", "epic", 1.5, 0.7, true, "fresh")
        val fEpicPredatorFreshSom = upsertFish("Сом европейский", "epic", 8.0, 4.0, true, "fresh")
        val fZheltoschek = upsertFish("Желтощёк", "epic", 8.0, 3.5, true, "fresh")
        val fEpicPredatorFreshArcticGolets = upsertFish("Голец арктический", "epic", 2.8, 1.2, true, "fresh")
        val fEpicPredatorFreshForelKumzha = upsertFish("Форель кумжа", "epic", 4.0, 1.5, true, "fresh")
        val fEpicPredatorFreshElectricEel = upsertFish("Угорь электрический", "epic", 15.0, 5.0, true, "fresh")
        val fEpicPredatorFreshRedTailSom = upsertFish("Сом краснохвостый", "epic", 30.0, 12.0, true, "fresh")
        val fEpicPredatorFreshAimara = upsertFish("Аймара", "epic", 8.0, 4.0, true, "fresh")
        val fEpicPredatorFreshTigerPseudoplatistoma   = upsertFish("Псевдоплатистома тигровая", "epic", 10.0, 5.0, true, "fresh")
        val fEpicPredatorFreshPeacockOkun = upsertFish("Павлиний окунь", "epic", 4.0, 2.0, true, "fresh")
        val fEpicPredatorFreshLenok = upsertFish("Ленок", "epic", 2.8, 1.2, true, "fresh")
        val fEpicPredatorFreshBlackKnife = upsertFish("Нож-рыба чёрная","epic", 0.70, 0.30, true, "fresh")
        val fEpicPredatorFreshSomVeslonosiy = upsertFish("Сом веслоносый", "epic", 7.0, 3.0, true, "fresh")
        val fEpicPredatorFreshBrachyplatistomaTiger = upsertFish("Брахиплатистома тигровая","epic",12.0,5.0,true, "fresh")

        // --- Fish: mythic пресные мирные---
        val fKoiKohaku      = upsertFish("Карп кои (Кохаку)",           "mythic", 2.5, 1.2, false, "fresh")
        val fKoiSanke       = upsertFish("Карп кои (Тайсё Сансёку)",    "mythic", 2.6, 1.3, false, "fresh")
        val fKoiShowa       = upsertFish("Карп кои (Сёва Сансёку)",     "mythic", 2.8, 1.4, false, "fresh")
        val fKoiUtsuri      = upsertFish("Карп кои (Уцуримоно)",        "mythic", 3.0, 1.5, false, "fresh")
        val fKoiBekko       = upsertFish("Карп кои (Бэкко)",            "mythic", 2.4, 1.1, false, "fresh")
        val fKoiTancho      = upsertFish("Карп кои (Тантё)",            "mythic", 2.7, 1.2, false, "fresh")
        val fKoiAsagi       = upsertFish("Карп кои (Асаги)",            "mythic", 3.2, 1.6, false, "fresh")
        val fKoiShusui      = upsertFish("Карп кои (Сюсуй)",            "mythic", 3.0, 1.4, false, "fresh")
        val fKoiKoromo      = upsertFish("Карп кои (Коромо)",           "mythic", 2.6, 1.2, false, "fresh")
        val fKoiGinrin      = upsertFish("Карп кои (Кингинрин)",        "mythic", 2.3, 1.0, false, "fresh")
        val fKoiKawarimono  = upsertFish("Карп кои (Каваримоно)",       "mythic", 3.0, 1.5, false, "fresh")
        val fKoiOgon        = upsertFish("Карп кои (Огон)",             "mythic", 3.4, 1.7, false, "fresh")
        val fKoiHikariM     = upsertFish("Карп кои (Хикари-моёмоно)",   "mythic", 2.9, 1.3, false, "fresh")
        val fKoiGoshiki     = upsertFish("Карп кои (Госики)",           "mythic", 2.8, 1.3, false, "fresh")
        val fKoiKumonryu    = upsertFish("Карп кои (Кумонрю)",          "mythic", 2.5, 1.1, false, "fresh")
        val fKoiDoitsu      = upsertFish("Карп кои (Дойцу-гои)",        "mythic", 2.6, 1.1, false, "fresh")
        val fMythicPeaceFreshBlackAmur      = upsertFish("Амур чёрный",                 "mythic",12.0, 5.0, false, "fresh")

        // --- Fish: mythic пресные хищные---
        val fMythicPredatorFreshNorthSnakehead  = upsertFish("Змееголов северный", "mythic", 4.0, 2.0, true, "fresh")
        val fMythicPredatorFreshAmurPike   = upsertFish("Щука амурская", "mythic", 5.0, 2.0, true, "fresh")
        val fMythicPredatorFreshKristivomer  = upsertFish("Кристивомер", "mythic", 10.0, 5.0, true, "fresh")
        val fMythicPredatorFreshDanubeLosos     = upsertFish("Лосось дунайский", "mythic", 10.0, 4.0, true, "fresh")
        val fMythicPredatorFreshZungaro    = upsertFish("Зунгаро", "mythic", 25.0, 10.0, true, "fresh")
        val fMythicPredatorFreshSkatMotoro     = upsertFish("Скат моторо", "mythic", 12.0, 5.0, true, "fresh")
        val fMythicPredatorFreshPayara = upsertFish("Паяра", "mythic", 7.0, 3.0, true, "fresh")

        // --- Fish: legendary пресные мирные---
        val fLegendaryPeaceFreshOsetr = upsertFish("Осётр европейский", "legendary", 12.0, 6.0, false, "fresh")
        val fYangtzeSturgeon = upsertFish("Янцзынский осётр", "legendary", 10.0, 5.0, false, "fresh")
        val fChineseSturgeon = upsertFish("Китайский осётр", "legendary", 18.0, 8.0, false, "fresh")

        // --- Fish: legendary пресные хищные---
        val fLegendaryPredatorFreshTaimen  = upsertFish("Таймень", "legendary", 15.0, 7.0, true, "fresh")
        upsertFish("Китайский веслонос", "legendary", 60.0, 25.0, true, "fresh")
        val fLegendaryPredatorFreshArapaima = upsertFish("Арапайма", "legendary", 80.0, 30.0, true, "fresh")
        val fLegendaryPredatorFreshPiraiba = upsertFish("Пираиба", "legendary", 70.0, 35.0, true, "fresh")
        val fLegendaryPredatorFreshBlackArowana  = upsertFish("Аравана чёрная", "legendary", 6.0, 3.0, true, "fresh")

        // --- Fish: common морские мирные---
        val fCommonPeaceSaltSeld  = upsertFish("Сельдь", "common", 0.3, 0.1, false, "salt")
        val fCommonPeaceSaltKilka = upsertFish("Килька", "common", 0.03, 0.01, false, "salt")
        val fCommonPeaceSaltMoiva = upsertFish("Мойва", "common", 0.04, 0.015, false, "salt")
        val fCommonPeaceSaltSardina = upsertFish("Сардина", "common", 0.12, 0.05, false, "salt")
        val fCommonPeaceSaltAnchous = upsertFish("Анчоус европейский", "common", 0.02, 0.01, false, "salt")
        val fCommonPeaceSaltStainedKefal  = upsertFish("Кефаль пятнистая", "common", 0.8, 0.4, false, "salt")
        val fCommonPeaceSaltTropicAnchous = upsertFish("Анчоус тропический", "common", 0.02, 0.01, false, "salt")
        val fCommonPeaceSaltSardinaIndian  = upsertFish("Сардина индийская", "common", 0.10, 0.05, false, "salt")
        val fCommonPeaceSaltBlueHrisiptera = upsertFish("Хризиптера синяя", "common", 0.04, 0.02, false, "salt")
        val fCommonPeaceSaltFusilerYellowTail  = upsertFish("Фузилёр жёлтохвостый", "common", 0.3, 0.1, false, "salt")
        val fCommonPeaceSaltTaran  = upsertFish("Тарань",  "common", 0.30, 0.12, false, "salt")
        val fCommonPeaceSaltClownfish = upsertFish("Рыба-клоун", "common", 0.15, 0.06, false, "salt")
        val fCommonPeaceSaltMangroveMullet = upsertFish("Кефаль мангровая", "common", 0.5, 0.2, false, "salt")
        val fCommonPeaceSaltPacificHerring = upsertFish("Сельдь тихоокеанская", "common", 0.35, 0.12, false, "salt")
        val fCommonPeaceSaltReefChromis = upsertFish("Хромис рифовый", "common", 0.06, 0.02, false, "salt")
        val fCommonPeaceSaltDamselfishYellowtail = upsertFish("Дамсел жёлтохвостый", "common", 0.07, 0.025, false, "salt")
        val fCommonPeaceSaltSeahorse = upsertFish("Морской конёк", "common", 0.02, 0.008, false, "salt")

        // --- Fish: common морские хищные---
        val fCommonPredatorSaltStavrida  = upsertFish("Ставрида", "common", 0.25, 0.1, true, "salt")
        val fCommonPredatorSaltKoryushka  = upsertFish("Корюшка", "common", 0.06, 0.02, true, "salt")
        val fCommonPredatorSaltBychok = upsertFish("Бычок-кругляк", "common", 0.12, 0.06, true, "salt")
        val fCommonPredatorSaltPacificOceanPerch = upsertFish("Тихоокеанский клювач", "common",     1.6,  0.7,  true, "salt")
        val fCommonPredatorSaltMangroveJack = upsertFish("Луциан серебристо-пятнистый", "common", 1.0, 0.4, true, "salt")
        val fCommonPredatorSaltReefScorpionfish = upsertFish("Скорпена бородатая", "common", 0.7, 0.3, true, "salt")
        val fCommonPredatorSaltStripedBarracuda = upsertFish("Барракуда полосатая", "common", 1.5, 0.7, true, "salt")
        val fCommonPredatorSaltStripedTrevally = upsertFish("Каранкс шестиполосый", "common", 0.9, 0.4, true, "salt")

        // --- Fish: uncommon морские мирные---
        val fUncommonPeaceSaltKefal  = upsertFish("Кефаль-лобан", "uncommon", 1.0, 0.5, false, "salt")
        val fUncommonPeaceSaltKambala  = upsertFish("Камбала морская", "uncommon", 0.8, 0.4, false, "salt")
        val fUncommonPeaceSaltPiksha = upsertFish("Пикша", "uncommon", 2.0, 1.0, false, "salt")
        val fUncommonPeaceSaltSaira = upsertFish("Сайра", "uncommon", 0.3, 0.15, false, "salt")
        val fUncommonPeaceSaltFlyFish = upsertFish("Летучая рыба", "uncommon", 0.4, 0.2, false, "salt")
        val fUncommonPeaceSaltTilyapiaMozambik   = upsertFish("Тиляпия мозамбикская", "uncommon", 1.0, 0.5, false, "salt")
        val fUncommonPeaceSaltParrotFish     = upsertFish("Рыба-попугай", "uncommon", 2.0, 1.0, false, "salt")
        val fUncommonPeaceSaltButterlyThreadnose = upsertFish("Бабочка нитеносная", "uncommon", 0.2, 0.08, false, "salt")
        val fUncommonPeaceSaltBarabulkaTropic   = upsertFish("Барабулька тропическая", "uncommon", 0.5, 0.2, false, "salt")
        val fUncommonPeaceSaltMoorishIdol = upsertFish("Идол мавританский", "uncommon", 0.25, 0.1, false, "salt")
        val fUncommonPeaceSaltBannerfishLongfin = upsertFish("Рыба-бабочка полосатая", "uncommon", 0.22, 0.09, false, "salt")
        val fUncommonPeaceSaltSurgeonPowderBlue = upsertFish("Гобиодон голубопятнистый", "uncommon", 0.03, 0.01, false, "salt")
        val fUncommonPeaceSaltCleanerWrasse = upsertFish("Губан-чистильщик", "uncommon", 0.03, 0.01, false, "salt")
        val fUncommonPeaceSaltSergeantMajor = upsertFish("Сержант-майор атлантический", "uncommon", 0.12, 0.05, false, "salt")

        // --- Fish: uncommon морские хищные---
        val fUncommonPredatorSaltSaida  = upsertFish("Сайда", "uncommon", 2.0, 1.0, true, "salt")
        val fUncommonPredatorSaltAtlanticSkumbria = upsertFish("Скумбрия атлантическая", "uncommon", 0.6, 0.25, true, "salt")
        val fUncommonPredatorSaltSeaSom   = upsertFish("Сом морской", "uncommon", 1.2, 0.6, true, "salt")
        val fUncommonPredatorSaltSeaSargan   = upsertFish("Сарган морской", "uncommon", 0.7, 0.3, true, "salt")
        val fUncommonPredatorSaltBychokMangroves = upsertFish("Бычок-пчёлка", "uncommon", 0.07, 0.03, true, "salt")
        val fUncommonPredatorSaltMerlang   = upsertFish("Мерланг","uncommon", 0.9,  0.4,  true, "salt")
        val fUncommonPredatorSaltReefGrouper = upsertFish("Группер леопардовый коралловый", "uncommon", 2.0, 1.0, true, "salt")
        val fUncommonPredatorSaltMangroveNeedlefish = upsertFish("Иглорыл-агухон", "uncommon", 0.9, 0.4, true, "salt")
        val fUncommonPredatorSaltBlacktipReefShark = upsertFish("Акула рифовая чёрнопёрая", "uncommon", 15.0, 6.0, true, "salt")

        // --- Fish: rare морские мирные---
        val fRarePeaceSaltGoldenSigan   = upsertFish("Сиган золотистый", "rare", 0.5, 0.2, false, "salt")
        val fRarePeaceSaltBlueHirurg   = upsertFish("Хирург голубой", "rare", 0.4, 0.15, false, "salt")
        val fRarePeaceSaltVyrezub  = upsertFish("Вырезуб", "rare",   1.4,  0.6,  false, "salt")
        val fRarePeaceSaltRabbitfishBlotched = upsertFish("Сиган коричневопятнистый", "rare", 0.7, 0.25, false, "salt")
        val fRarePeaceSaltSurgeonClown = upsertFish("Хирург полосатый", "rare", 0.6, 0.2, false, "salt")
        val fRarePeaceSaltRoyalGramma = upsertFish("Грамма королевская", "rare", 0.02, 0.008, false, "salt")
        val fRarePeaceSaltRoyalAngel = upsertFish("Ангел королевский", "rare", 0.4, 0.15, false, "salt")

        // --- Fish: rare морские хищные---
        val fRarePredatorSaltTreska  = upsertFish("Треска", "rare", 3.0, 1.5, true, "salt")
        val fRarePredatorSaltSeaForel  = upsertFish("Форель морская", "rare", 1.5, 0.7, true, "salt")
        val fRarePredatorSaltLavrak = upsertFish("Лаврак", "rare", 2.0, 1.0, true, "salt")
        val fRarePredatorSaltDorado = upsertFish("Дорадо", "rare", 6.0, 3.0, true, "salt")
        val fRarePredatorSaltWahoo = upsertFish("Ваху", "rare", 10.0, 5.0, true, "salt")
        val fRarePredatorSaltAlbakor = upsertFish("Альбакор", "rare", 18.0, 7.0, true, "salt")
        val fRarePredatorSaltSnook= upsertFish("Снук", "rare", 4.0, 2.0, true, "salt")
        val fRarePredatorSaltMangrovesLucian= upsertFish("Луциан мангровый", "rare", 2.0, 1.0, true, "salt")
        val fRarePredatorSaltAlbula= upsertFish("Альбула", "rare", 3.0, 1.0, true, "salt")
        val fRarePredatorSaltSpanishSkumbria= upsertFish("Скумбрия испанская", "rare", 4.0, 2.0, true, "salt")
        val fRarePredatorSaltTitanSpinorog= upsertFish("Спинорог-титан", "rare", 3.0, 1.0, true, "salt")
        val fRarePredatorSaltGorbusha = upsertFish("Горбуша", "rare", 1.8, 0.8, true, "salt")
        val fRarePredatorSaltKeta = upsertFish("Кета","rare", 4.5, 2.0, true, "salt")
        val fRarePredatorSaltMorayStarry= upsertFish("Мурена звёздчатая",  "rare", 1.2, 0.5, true, "salt")
        val fRarePredatorSaltLionfish = upsertFish("Крылатка зебровая", "rare", 0.7, 0.3, true, "salt")
        val fRarePredatorSaltTrumpetfish = upsertFish("Рыба-флейта", "rare", 0.6, 0.25, true, "salt")

        // --- Fish: epic морские мирные---
        val fEpicPeaceSaltTurbo = upsertFish("Тюрбо", "epic", 6.0, 3.0, false, "salt")
        val fEpicPeaceSaltMoonFish= upsertFish("Рыба-луна", "epic", 220.0, 90.0, false, "salt")
        val fEpicPeaceSaltMilkfish= upsertFish("Молочная рыба", "epic", 3.5, 1.5, false, "salt")
        val fEpicPeaceSaltEmperorAngel    = upsertFish("Ангел императорский", "epic", 0.5, 0.2, false, "salt")
        val fEpicPeaceSaltMandarinFish = upsertFish("Мандариновая рыба", "epic", 0.03, 0.015, false, "salt")

        // --- Fish: epic морские хищные---
        val fEpicPredatorSaltLososAtlantic = upsertFish("Лосось атлантический", "epic", 6.0, 3.0, true, "salt")
        val fEpicPredatorSaltParusnik= upsertFish("Парусник", "epic", 30.0, 12.0, true, "salt")
        val fEpicPredatorSaltSwordFish = upsertFish("Рыба-меч", "epic", 55.0, 25.0, true, "salt")
        val fEpicPredatorSaltAkulaMako = upsertFish("Акула мако", "epic", 70.0, 30.0, true, "salt")
        val fEpicPredatorSaltBarramundi    = upsertFish("Баррамунди", "epic", 10.0, 5.0, true, "salt")
        val fEpicPredatorSaltBlueKaranks  = upsertFish("Каранкс голубой", "epic", 5.0, 2.0, true, "salt")
        val fEpicPredatorSaltBigBarracuda = upsertFish("Барракуда большая", "epic", 12.0, 6.0, true, "salt")
        val fEpicPredatorSaltPermit   = upsertFish("Пермит", "epic", 6.0, 3.0, true, "salt")
        val fEpicPredatorSaltCoralGrouper = upsertFish("Группер коралловый", "epic", 5.0, 2.0, true, "salt")
        val fEpicPredatorSaltKatran= upsertFish("Катран обыкновенный","epic",     7.0,  3.0,  true, "salt")
        val fEpicPredatorSaltMorayEuropean = upsertFish("Мурена европейская", "epic", 3.0, 1.2, true, "salt")

        // --- Fish: mythic морские мирные---
        val fMythicPeaceSaltPelingas= upsertFish("Пеленгас","mythic", 3.0, 1.2, false, "salt")

        // --- Fish: mythic морские хищные---
        val fMythicPredatorSaltCubera     = upsertFish("Кубера", "mythic", 12.0, 5.0, true, "salt")
        val fMythicPredatorSaltWolffish   = upsertFish("Зубатка пятнистая", "mythic", 8.0, 3.0, true, "salt")
        val fMythicPredatorSaltYellowTunec     = upsertFish("Тунец желтоперый", "mythic", 50.0, 20.0, true, "salt")
        val fMythicPredatorSaltBlackSnook = upsertFish("Снук чёрный", "mythic", 8.0, 3.0, true, "salt")
        val fMythicPredatorSaltNapoleonFish   = upsertFish("Рыба-наполеон", "mythic", 35.0, 15.0, true, "salt")
        val fMythicPredatorSaltKonger= upsertFish("Конгер", "mythic",6.0,  3.0,  true, "salt")
        val fMythicPredatorSaltMorayGiant    = upsertFish("Мурена гигантская",  "mythic", 14.0, 6.0, true, "salt")

        // --- Fish: legendary морские мирные---
        val fLegendaryPeaceSaltSeldyanoyKorol = upsertFish("Сельдяной король", "legendary", 120.0, 50.0, false, "salt")

        // --- Fish: legendary морские хищные---
        val fLegendaryPredatorSaltPaltus = upsertFish("Палтус", "legendary", 20.0, 10.0, true, "salt")
        val fLegendaryPredatorSaltBeluga = upsertFish("Белуга", "legendary", 40.0, 20.0, true, "salt")
        val fLegendaryPredatorSaltBlueMarlin = upsertFish("Марлин синий", "legendary", 180.0, 80.0, true, "salt")
        val fLegendaryPredatorSaltBlueTunec = upsertFish("Тунец синеперый", "legendary", 200.0, 90.0, true, "salt")
        val fLegendaryPredatorSaltTarpon   = upsertFish("Тарпон", "legendary", 25.0, 12.0, true, "salt")
        val fLegendaryPredatorSaltGiantKaranks = upsertFish("Каранкс гигантский", "legendary", 25.0, 10.0, true, "salt")

        // --- Event-only fish: Афслёйтдейк / Vismigratierivier ---
        upsertFish("Колюшка трёхиглая", "common", 0.006, 0.003, true, "fresh")
        upsertFish("Камбала речная", "uncommon", 0.45, 0.20, true, "salt")
        upsertFish("Финта", "rare", 0.8, 0.35, false, "salt")
        upsertFish("Минога речная", "rare", 0.12, 0.05, true, "fresh")
        upsertFish("Хоутинг", "epic", 1.2, 0.5, false, "fresh")
        upsertFish("Минога морская", "mythic", 1.6, 0.7, true, "salt")
        upsertFish("Алоза европейская", "legendary", 2.0, 0.8, false, "salt")

        // --- Event-only fish: Columbia River Gorge ---
        upsertFish("Пикеминноу северный", "common", 0.6, 0.25, true, "fresh")
        upsertFish("Чизелмаут", "common", 0.25, 0.10, false, "fresh")
        upsertFish("Пимут", "common", 0.18, 0.08, false, "fresh")
        upsertFish("Окунь малоротый", "uncommon", 0.6, 0.25, true, "fresh")
        val fSomikKanalniy = upsertFish("Сомик канальный", "uncommon", 1.5, 0.7, true, "fresh")
        upsertFish("Судак светлопёрый", "rare", 1.5, 0.7, true, "fresh")
        upsertFish("Алоза американская", "rare", 1.0, 0.4, false, "salt")
        upsertFish("Кижуч", "rare", 4.0, 1.8, true, "salt")
        upsertFish("Нерка", "rare", 2.5, 1.0, true, "salt")
        upsertFish("Форель стальноголовая", "epic", 4.0, 1.8, true, "fresh")
        upsertFish("Минога тихоокеанская", "mythic", 0.45, 0.20, true, "salt")
        upsertFish("Чавыча", "mythic", 8.0, 3.5, true, "salt")
        upsertFish("Осётр белый", "legendary", 25.0, 12.0, false, "fresh")

        // December 2026 Tasaki Kannon event fish.
        upsertFish("Японская скумбрия", "common", 0.45, 0.2, true, "salt")
        upsertFish("Красный пагр", "uncommon", 2.0, 0.9, true, "salt")
        upsertFish("Японская сабля-рыба", "rare", 1.4, 0.6, true, "salt")
        upsertFish("Полосатый ножезуб", "rare", 2.2, 0.9, true, "salt")
        upsertFish("Жёлтохвостая лакедра", "epic", 6.0, 2.5, true, "salt")
        upsertFish("Длиннозубый групер", "mythic", 13.0, 5.0, true, "salt")
        upsertFish("Японский латес", "legendary", 16.0, 7.0, true, "salt")

        // January Great Barrier Reef event fish.
        upsertFish("Талассома лунная", "common", 0.35, 0.15, true, "salt")
        upsertFish("Рыба-носорог однорогая", "uncommon", 1.1, 0.5, false, "salt")
        upsertFish("Рыба-ёж длинноиглая", "uncommon", 0.8, 0.35, true, "salt")
        upsertFish("Летрин звёздчатый", "rare", 3.2, 1.4, true, "salt")
        upsertFish("Луциан трёхполосый", "epic", 6.2, 2.5, true, "salt")
        upsertFish("Групер гигантский", "mythic", 45.0, 20.0, true, "salt")
        upsertFish("Акула-молот гигантская", "legendary", 155.0, 65.0, true, "salt")

        // Keep the original seed order and names stable for existing catch records.
        val pondKoi = listOf(
            fKoiKohaku, fKoiSanke, fKoiShowa, fKoiUtsuri,
            fKoiBekko, fKoiTancho, fKoiAsagi, fKoiShusui,
            fKoiKoromo, fKoiGinrin, fKoiKawarimono, fKoiOgon,
            fKoiHikariM, fKoiGoshiki, fKoiKumonryu, fKoiDoitsu,
            upsertFish("Карп кои (Кудзяку)", "mythic", 2.8, 1.3, false, "fresh"),
            upsertFish("Карп кои (Отиба Сигурэ)", "mythic", 3.1, 1.5, false, "fresh"),
            upsertFish("Карп кои (Мидори-гои)", "mythic", 2.6, 1.2, false, "fresh"),
            upsertFish("Карп кои (Сорагои)", "mythic", 3.2, 1.6, false, "fresh"),
            upsertFish("Карп кои (Карасигои)", "mythic", 3.4, 1.7, false, "fresh"),
            upsertFish("Карп кои (Хадзиро)", "mythic", 2.5, 1.1, false, "fresh"),
            upsertFish("Карп кои (Ки Уцури)", "mythic", 2.9, 1.4, false, "fresh"),
            upsertFish("Карп кои (Хи Уцури)", "mythic", 3.0, 1.5, false, "fresh"),
            upsertFish("Карп кои (Платиновый Огон)", "mythic", 3.2, 1.6, false, "fresh"),
            upsertFish("Карп кои (Бэни Кикокурю)", "mythic", 2.7, 1.2, false, "fresh"),
            upsertFish("Карп кои (Кикусуй)", "mythic", 2.4, 1.1, false, "fresh"),
            upsertFish("Карп кои (Кин Ки Уцури)", "mythic", 2.9, 1.3, false, "fresh"),
            upsertFish("Карп кои (Ака Мацуба)", "mythic", 2.8, 1.4, false, "fresh"),
            upsertFish("Карп кои (Хирэнага Харивакэ)", "mythic", 2.3, 1.1, false, "fresh"),
        )

        val lotusGoldfish = listOf(
            upsertFish("Рыбка золотая (Обыкновенная)", "mythic", 0.22, 0.088, false, "fresh"),
            upsertFish("Рыбка золотая (Шубункин лондонский)", "mythic", 0.19, 0.076, false, "fresh"),
            upsertFish("Рыбка золотая (Шубункин бристольский)", "mythic", 0.18, 0.072, false, "fresh"),
            upsertFish("Рыбка золотая (Комета)", "mythic", 0.16, 0.064, false, "fresh"),
            upsertFish("Рыбка золотая (Дзикин)", "mythic", 0.15, 0.06, false, "fresh"),
            upsertFish("Рыбка золотая (Вакин)", "mythic", 0.2, 0.08, false, "fresh"),
            upsertFish("Рыбка золотая (Веерохвост)", "mythic", 0.16, 0.064, false, "fresh"),
            upsertFish("Рыбка золотая (Жемчужинка)", "mythic", 0.12, 0.048, false, "fresh"),
            upsertFish("Рыбка золотая (Рюкин)", "mythic", 0.18, 0.072, false, "fresh"),
            upsertFish("Рыбка золотая (Вуалехвост)", "mythic", 0.15, 0.06, false, "fresh"),
            upsertFish("Рыбка золотая (Телескоп чёрный)", "mythic", 0.14, 0.056, false, "fresh"),
            upsertFish("Рыбка золотая (Телескоп)", "mythic", 0.13, 0.052, false, "fresh"),
            upsertFish("Рыбка золотая (Бабочка)", "mythic", 0.12, 0.048, false, "fresh"),
            upsertFish("Рыбка золотая (Оранда)", "mythic", 0.2, 0.08, false, "fresh"),
            upsertFish("Рыбка золотая (Красная шапочка)", "mythic", 0.17, 0.068, false, "fresh"),
            upsertFish("Рыбка золотая (Тосакин)", "mythic", 0.14, 0.056, false, "fresh"),
            upsertFish("Рыбка золотая (Львиноголовка)", "mythic", 0.18, 0.072, false, "fresh"),
            upsertFish("Рыбка золотая (Ранчу)", "mythic", 0.16, 0.064, false, "fresh"),
            upsertFish("Рыбка золотая (Водяные глазки)", "mythic", 0.1, 0.04, false, "fresh"),
            upsertFish("Рыбка золотая (Звездочёт)", "mythic", 0.08, 0.032, false, "fresh"),
            upsertFish("Рыбка золотая (Помпон)", "mythic", 0.12, 0.048, false, "fresh"),
        )

        // --- Rods ---
        if (!missingOnly) {
            upsertRod("spark", "Искра", 0.0, null, null)
            upsertRod("dew",   "Роса",  15.0, "fresh", false, priceStars = 10)
            upsertRod("stream","Поток", 150.0, "fresh", true, priceStars = 40)
            upsertRod("abyss", "Глубь", 450.0, "salt",  false, priceStars = 70)
            upsertRod("storm", "Шторм", 1000.0, "salt", true, priceStars = 100)
        }

        // --- Weights per location ---

        // Пруд мирные
        setLFWeight(pond, fCommonPeaceFreshKaras, 1.1)
        setLFWeight(pond, fCommonPeaceFreshPlotva, 1.0)
        setLFWeight(pond, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(pond, fCommonPeaceFreshUkleyka, 0.7)
        setLFWeight(pond, fCommonPeaceFreshPeskar, 0.7)
        setLFWeight(pond, fCommonPeaceFreshKrasnoperka, 0.7)
        setLFWeight(pond, fCommonPeaceFreshGustera, 0.5)
        setLFWeight(pond, fCommonPeaceFreshVerhoplavka, 0.5)
        setLFWeight(pond, fCommonPeaceFreshVyun, 0.45)
        setLFWeight(pond, fUncommonPeaceFreshLesch, 0.4)
        setLFWeight(pond, fUncommonPeaceFreshPelyad, 0.3)
        setLFWeight(pond, fUncommonPeaceFreshLin, 0.2)
        setLFWeight(pond, fRarePeaceFreshKarp, 0.15)
        // Redistribute the original 16 × 0.01 pool weight across all varieties.
        val koiWeight = 0.16 / pondKoi.size
        pondKoi.forEach { setLFWeight(pond, it, koiWeight) }

        // Пруд хищные
        setLFWeight(pond, fCommonPredatorFreshErsch, 0.7)
        setLFWeight(pond, fCommonPredatorFreshRotan, 0.6)
        setLFWeight(pond, fCommonPredatorFreshOkun, 0.4)
        setLFWeight(pond, fUncommonPredatorFreshYaz, 0.25)
        setLFWeight(pond, fRarePredatorFreshSchuka, 0.12)
        setLFWeight(pond, fEpicPredatorFreshEelEuropean, 0.06)
        setLFWeight(pond, fEpicPredatorFreshSom, 0.03)

        // Болото мирные
        setLFWeight(swamp, fCommonPeaceFreshKaras, 0.9)
        setLFWeight(swamp, fCommonPeaceFreshKrasnoperka, 0.8)
        setLFWeight(swamp, fCommonPeaceFreshGustera, 0.7)
        setLFWeight(swamp, fCommonPeaceFreshVyun, 0.6)
        setLFWeight(swamp, fCommonPeaceFreshPlotva, 0.5)
        setLFWeight(swamp, fCommonPeaceFreshVerhoplavka, 0.5)
        setLFWeight(swamp, fCommonPeaceFreshPeskar, 0.4)
        setLFWeight(swamp, fUncommonPeaceFreshLin, 0.3)
        setLFWeight(swamp, fRarePeaceFreshKarp, 0.2)

        // Болото хищные
        setLFWeight(swamp, fCommonPredatorFreshRotan, 1.0)
        setLFWeight(swamp, fCommonPredatorFreshErsch, 0.7)
        setLFWeight(swamp, fCommonPredatorFreshOkun, 0.6)
        setLFWeight(swamp, fUncommonPredatorFreshYaz, 0.4)
        setLFWeight(swamp, fRarePredatorFreshSchuka, 0.2);
        setLFWeight(swamp, fEpicPredatorFreshEelEuropean, 0.1)
        setLFWeight(swamp, fEpicPredatorFreshSom, 0.04)
        setLFWeight(swamp, fMythicPredatorFreshNorthSnakehead, 0.02)

        // Река мирные
        setLFWeight(river, fCommonPeaceFreshPlotva, 0.9)
        setLFWeight(river, fCommonPeaceFreshKaras, 0.8)
        setLFWeight(river, fCommonPeaceFreshPeskar, 0.7)
        setLFWeight(river, fCommonPeaceFreshGustera, 0.65)
        setLFWeight(river, fCommonPeaceFreshElets, 0.6);
        setLFWeight(river, fCommonPeaceFreshKrasnoperka, 0.6)
        setLFWeight(river, fCommonPeaceFreshVyun, 0.5)
        setLFWeight(river, fCommonPeaceFreshVobla, 0.5)
        setLFWeight(river, fUncommonPeaceFreshLesch, 0.5)
        setLFWeight(river, fUncommonPeaceFreshSig, 0.45);
        setLFWeight(river, fUncommonPeaceFreshChehon, 0.4)
        setLFWeight(river, fUncommonPeaceFreshPelyad, 0.04)
        setLFWeight(river, fRarePeaceFreshKarp, 0.3)
        setLFWeight(river, fRarePeaceFreshOmul, 0.25)
        setLFWeight(river, fRarePeaceFreshMuksun, 0.2)
        setLFWeight(river, fRarePeaceFreshTolstolobik, 0.2)
        setLFWeight(river, fRarePeaceFreshWhiteAmur, 0.15)
        setLFWeight(river, fEpicPeaceFreshSterlyad, 0.05)
        setLFWeight(river, fLegendaryPeaceFreshOsetr, 0.02)

        // Река хищные
        setLFWeight(river, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(river, fCommonPredatorFreshErsch, 0.8)
        setLFWeight(river, fCommonPredatorFreshBersh, 0.75)
        setLFWeight(river, fUncommonPredatorFreshGolavl, 0.6)
        setLFWeight(river, fUncommonPredatorFreshYaz, 0.5)
        setLFWeight(river, fUncommonPredatorFreshNalim, 0.4)
        setLFWeight(river, fRarePredatorFreshSudak, 0.35)
        setLFWeight(river, fRarePredatorFreshZhereh, 0.3)
        setLFWeight(river, fRarePredatorFreshSchuka, 0.25)
        setLFWeight(river, fEpicPredatorFreshEelEuropean, 0.1)
        setLFWeight(river, fEpicPredatorFreshSom, 0.08)
        setLFWeight(river, fMythicPredatorFreshAmurPike, 0.03)
        setLFWeight(river, fMythicPredatorFreshNorthSnakehead, 0.02)

        // Озеро мирные
        setLFWeight(lake, fCommonPeaceFreshKaras, 0.9)
        setLFWeight(lake, fCommonPeaceFreshPlotva, 0.8)
        setLFWeight(lake, fCommonPeaceFreshGustera, 0.7)
        setLFWeight(lake, fCommonPeaceFreshKrasnoperka, 0.6)
        setLFWeight(lake, fCommonPeaceFreshPeskar, 0.3)
        setLFWeight(lake, fCommonPeaceFreshElets, 0.3)
        setLFWeight(lake, fUncommonPeaceFreshLesch, 0.5)
        setLFWeight(lake, fUncommonPeaceFreshPelyad, 0.45)
        setLFWeight(lake, fUncommonPeaceFreshSig, 0.4)
        setLFWeight(lake, fUncommonPeaceFreshChehon, 0.35)
        setLFWeight(lake, fRarePeaceFreshKarp, 0.35)
        setLFWeight(lake, fRarePeaceFreshTolstolobik, 0.3)
        setLFWeight(lake, fRarePeaceFreshOmul, 0.25)
        setLFWeight(lake, fRarePeaceFreshMuksun, 0.2)
        setLFWeight(lake, fRarePeaceFreshWhiteAmur, 0.2)
        setLFWeight(lake, fEpicPeaceFreshSterlyad, 0.07)
        setLFWeight(lake, fLegendaryPeaceFreshOsetr, 0.05)

        // Озеро хищные
        setLFWeight(lake, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(lake, fCommonPredatorFreshErsch, 0.8)
        setLFWeight(lake, fCommonPredatorFreshBersh, 0.6)
        setLFWeight(lake, fUncommonPredatorFreshYaz, 0.55)
        setLFWeight(lake, fUncommonPredatorFreshGolavl, 0.5)
        setLFWeight(lake, fUncommonPredatorFreshNalim, 0.4)
        setLFWeight(lake, fRarePredatorFreshSchuka, 0.35)
        setLFWeight(lake, fRarePredatorFreshHarius, 0.3)
        setLFWeight(lake, fEpicPredatorFreshSom, 0.12)
        setLFWeight(lake, fEpicPredatorFreshEelEuropean, 0.08)
        setLFWeight(lake, fEpicPredatorFreshLenok, 0.06)
        setLFWeight(lake, fMythicPredatorFreshKristivomer, 0.05)
        setLFWeight(lake, fLegendaryPredatorFreshTaimen, 0.03)

        // Озеро лотосов
        setLFWeight(lotusLake, fCommonPeaceFreshKaras, 0.9)
        setLFWeight(lotusLake, fCommonPeaceFreshVerhoplavka, 0.68)
        setLFWeight(lotusLake, fCommonPeaceFreshVyun, 1.05)
        setLFWeight(lotusLake, fZheltyySomik, 0.55)
        setLFWeight(lotusLake, fCommonPeaceFreshPlotva, 0.65)
        setLFWeight(lotusLake, fCommonPeaceFreshUkleyka, 0.68)
        setLFWeight(lotusLake, fCommonPeaceFreshGustera, 0.48)
        setLFWeight(lotusLake, fCommonPeaceFreshKrasnoperka, 0.47)
        setLFWeight(lotusLake, fCommonPredatorFreshRotan, 0.45)
        setLFWeight(lotusLake, fUncommonPeaceFreshLin, 0.47)
        setLFWeight(lotusLake, fAmurskiySom, 0.4)
        setLFWeight(lotusLake, fUncommonPeaceFreshLesch, 0.4)
        setLFWeight(lotusLake, fUncommonPredatorFreshYaz, 0.32)
        setLFWeight(lotusLake, fSomikKanalniy, 0.3)
        setLFWeight(lotusLake, fRarePeaceFreshTolstolobik, 0.35)
        setLFWeight(lotusLake, fRarePeaceFreshWhiteAmur, 0.32)
        setLFWeight(lotusLake, fRarePeaceFreshKarp, 0.3)
        setLFWeight(lotusLake, fAuha, 0.25)
        setLFWeight(lotusLake, fRarePredatorFreshSudak, 0.22)
        setLFWeight(lotusLake, fRarePredatorFreshSchuka, 0.2)
        setLFWeight(lotusLake, fKitayskiyChukuchan, 0.08)
        setLFWeight(lotusLake, fZheltoschek, 0.06)
        setLFWeight(lotusLake, fMythicPeaceFreshBlackAmur, 0.03)
        setLFWeight(lotusLake, fMythicPredatorFreshNorthSnakehead, 0.025)
        setLFWeight(lotusLake, fYangtzeSturgeon, 0.04)
        setLFWeight(lotusLake, fChineseSturgeon, 0.03)
        val goldfishWeight = 0.16 / lotusGoldfish.size
        lotusGoldfish.forEach { setLFWeight(lotusLake, it, goldfishWeight) }

        // Водохранилище мирные
        setLFWeight(reservoir, fCommonPeaceFreshPlotva, 0.8)
        setLFWeight(reservoir, fCommonPeaceFreshKaras, 0.75)
        setLFWeight(reservoir, fCommonPeaceFreshKrasnoperka, 0.75)
        setLFWeight(reservoir, fCommonPeaceFreshUkleyka, 0.7)
        setLFWeight(reservoir, fCommonPeaceFreshGustera, 0.6)
        setLFWeight(reservoir, fCommonPeaceFreshPeskar, 0.5)
        setLFWeight(reservoir, fCommonPeaceFreshVyun, 0.45)
        setLFWeight(reservoir, fUncommonPeaceFreshLesch, 0.45)
        setLFWeight(reservoir, fUncommonPeaceFreshPelyad, 0.4)
        setLFWeight(reservoir, fUncommonPeaceFreshLin, 0.25)
        setLFWeight(reservoir, fRarePeaceFreshKarp, 0.25)
        setLFWeight(reservoir, fRarePeaceFreshTolstolobik, 0.2)
        setLFWeight(reservoir, fRarePeaceFreshWhiteAmur, 0.2)
        setLFWeight(reservoir, fRarePeaceFreshMuksun, 0.15)
        setLFWeight(reservoir, fEpicPeaceFreshSterlyad, 0.05)
        setLFWeight(reservoir, fMythicPeaceFreshBlackAmur, 0.035)
        setLFWeight(reservoir, fLegendaryPeaceFreshOsetr, 0.02)

        // Водохранилище хищные
        setLFWeight(reservoir, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(reservoir, fCommonPredatorFreshErsch, 0.75)
        setLFWeight(reservoir, fCommonPredatorFreshBersh, 0.65)
        setLFWeight(reservoir, fUncommonPredatorFreshYaz, 0.5)
        setLFWeight(reservoir, fUncommonPredatorFreshNalim, 0.45)
        setLFWeight(reservoir, fRarePredatorFreshSchuka, 0.3)
        setLFWeight(reservoir, fRarePredatorFreshSudak, 0.25)
        setLFWeight(reservoir, fRarePredatorFreshZhereh, 0.25)
        setLFWeight(reservoir, fEpicPredatorFreshSom, 0.15)
        setLFWeight(reservoir, fEpicPredatorFreshEelEuropean, 0.1)

        // Горная река мирные
        setLFWeight(mtnRiver, fCommonPeaceFreshPlotva, 0.8)
        setLFWeight(mtnRiver, fCommonPeaceFreshUkleyka, 0.7)
        setLFWeight(mtnRiver, fCommonPeaceFreshGolyan, 0.65)
        setLFWeight(mtnRiver, fCommonPeaceFreshPeskar, 0.6)
        setLFWeight(mtnRiver, fCommonPeaceFreshKaras, 0.6)
        setLFWeight(mtnRiver, fCommonPeaceFreshElets, 0.5)
        setLFWeight(mtnRiver, fUncommonPeaceFreshSig, 0.4)
        setLFWeight(mtnRiver, fRarePeaceFreshOmul, 0.4)
        setLFWeight(mtnRiver, fRarePeaceFreshKarp, 0.35)
        setLFWeight(mtnRiver, fEpicPeaceFreshSterlyad, 0.05)
        setLFWeight(mtnRiver, fLegendaryPeaceFreshOsetr, 0.02)

        // Горная река хищные
        setLFWeight(mtnRiver, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(mtnRiver, fCommonPredatorFreshErsch, 0.6)
        setLFWeight(mtnRiver, fUncommonPredatorFreshGolavl, 0.5)
        setLFWeight(mtnRiver, fUncommonPredatorFreshNalim, 0.5)
        setLFWeight(mtnRiver, fUncommonPredatorFreshYaz, 0.45)
        setLFWeight(mtnRiver, fRarePredatorFreshForelStream, 0.4)
        setLFWeight(mtnRiver, fRarePredatorFreshHarius, 0.3)
        setLFWeight(mtnRiver, fRarePredatorFreshSchuka, 0.15)
        setLFWeight(mtnRiver, fEpicPredatorFreshArcticGolets, 0.1)
        setLFWeight(mtnRiver, fEpicPredatorFreshForelKumzha, 0.07)
        setLFWeight(mtnRiver, fEpicPredatorFreshLenok, 0.06)
        setLFWeight(mtnRiver, fMythicPredatorFreshDanubeLosos, 0.04)
        setLFWeight(mtnRiver, fLegendaryPredatorFreshTaimen, 0.03)

        // Дельта реки пресная мирная
        setLFWeight(delta, fCommonPeaceFreshVobla, 0.85)
        setLFWeight(delta, fCommonPeaceFreshPlotva, 0.8)
        setLFWeight(delta, fCommonPeaceFreshGustera, 0.75)
        setLFWeight(delta, fCommonPeaceFreshKrasnoperka, 0.75)
        setLFWeight(delta, fCommonPeaceFreshPeskar, 0.6)
        setLFWeight(delta, fUncommonPeaceFreshChehon, 0.5)
        setLFWeight(delta, fUncommonPeaceFreshLesch, 0.5)
        setLFWeight(delta, fUncommonPeaceFreshPelyad, 0.3)
        setLFWeight(delta, fRarePeaceFreshTolstolobik, 0.3)
        setLFWeight(delta, fRarePeaceFreshWhiteAmur, 0.25)
        setLFWeight(delta, fRarePeaceFreshOmul, 0.2)
        setLFWeight(delta, fEpicPeaceFreshSterlyad, 0.08)
        setLFWeight(delta, fMythicPeaceFreshBlackAmur, 0.04)
        setLFWeight(delta, fLegendaryPeaceFreshOsetr, 0.03)

        // Дельта реки пресная хищная
        setLFWeight(delta, fCommonPredatorFreshErsch, 0.9)
        setLFWeight(delta, fCommonPredatorFreshOkun, 0.9)
        setLFWeight(delta, fCommonPredatorFreshBersh, 0.7)
        setLFWeight(delta, fUncommonPredatorFreshYaz, 0.55)
        setLFWeight(delta, fUncommonPredatorFreshGolavl, 0.5)
        setLFWeight(delta, fUncommonPredatorFreshNalim, 0.5)
        setLFWeight(delta, fRarePredatorFreshSudak, 0.35)
        setLFWeight(delta, fRarePredatorFreshSchuka, 0.3)
        setLFWeight(delta, fRarePredatorFreshZhereh, 0.25)
        setLFWeight(delta, fRarePredatorSaltLavrak, 0.18)
        setLFWeight(delta, fEpicPredatorFreshSom, 0.12)
        setLFWeight(delta, fEpicPredatorFreshEelEuropean, 0.07)
        setLFWeight(delta, fMythicPredatorFreshAmurPike, 0.02)

        // Дельта реки соленая мирная
        setLFWeight(delta, fCommonPeaceSaltSeld, 0.9)
        setLFWeight(delta, fCommonPeaceSaltKilka, 0.8)
        setLFWeight(delta, fCommonPeaceSaltSardina, 0.6)
        setLFWeight(delta, fCommonPeaceSaltMoiva, 0.6)
        setLFWeight(delta, fCommonPeaceSaltAnchous, 0.55)
        setLFWeight(delta, fCommonPeaceSaltTaran, 0.45)
        setLFWeight(delta, fCommonPeaceSaltStainedKefal, 0.4)
        setLFWeight(delta, fCommonPeaceSaltSardinaIndian, 0.2)
        setLFWeight(delta, fUncommonPeaceSaltKefal, 0.45)
        setLFWeight(delta, fUncommonPeaceSaltKambala, 0.2)
        setLFWeight(delta, fRarePeaceSaltVyrezub, 0.2)
        setLFWeight(delta, fEpicPeaceSaltMilkfish, 0.08)
        setLFWeight(delta, fMythicPeaceSaltPelingas, 0.03)

        // Дельта реки соленая хищная
        setLFWeight(delta, fCommonPredatorSaltBychok, 0.9)
        setLFWeight(delta, fCommonPredatorSaltKoryushka, 0.85)
        setLFWeight(delta, fUncommonPredatorSaltSeaSargan, 0.5)
        setLFWeight(delta, fUncommonPredatorSaltSeaSom, 0.35)
        setLFWeight(delta, fRarePredatorSaltGorbusha, 0.35)
        setLFWeight(delta, fRarePredatorSaltKeta, 0.3)
        setLFWeight(delta, fRarePredatorSaltSeaForel, 0.25)
        setLFWeight(delta, fRarePredatorSaltLavrak, 0.2)
        setLFWeight(delta, fEpicPredatorSaltLososAtlantic, 0.1)
        setLFWeight(delta, fLegendaryPredatorSaltBeluga, 0.02)

        // Прибрежье моря мирная
        setLFWeight(coast, fCommonPeaceSaltSeld, 0.9)
        setLFWeight(coast, fCommonPeaceSaltSardina, 0.8)
        setLFWeight(coast, fCommonPeaceSaltAnchous, 0.8)
        setLFWeight(coast, fCommonPeaceSaltKilka, 0.8)
        setLFWeight(coast, fCommonPeaceSaltMoiva, 0.7)
        setLFWeight(coast, fCommonPeaceSaltTaran, 0.65)
        setLFWeight(coast, fUncommonPeaceSaltKefal, 0.5)
        setLFWeight(coast, fUncommonPeaceSaltBarabulkaTropic, 0.5)
        setLFWeight(coast, fUncommonPeaceSaltKambala, 0.35)
        setLFWeight(coast, fRarePeaceSaltVyrezub, 0.25)
        setLFWeight(coast, fEpicPeaceSaltTurbo, 0.08)
        setLFWeight(coast, fMythicPeaceSaltPelingas, 0.04)

        // Прибрежье моря хищная
        setLFWeight(coast, fCommonPredatorSaltKoryushka, 0.9)
        setLFWeight(coast, fCommonPredatorSaltBychok, 0.8)
        setLFWeight(coast, fCommonPredatorSaltPacificOceanPerch, 0.7)
        setLFWeight(coast, fCommonPredatorSaltStavrida, 0.6)
        setLFWeight(coast, fUncommonPredatorSaltAtlanticSkumbria, 0.5)
        setLFWeight(coast, fUncommonPredatorSaltSeaSargan, 0.45)
        setLFWeight(coast, fUncommonPredatorSaltMerlang, 0.4)
        setLFWeight(coast, fRarePredatorSaltSpanishSkumbria, 0.4)
        setLFWeight(coast, fRarePredatorSaltDorado, 0.4)
        setLFWeight(coast, fRarePredatorSaltSeaForel, 0.35)
        setLFWeight(coast, fRarePredatorSaltGorbusha, 0.35)
        setLFWeight(coast, fRarePredatorSaltLavrak, 0.3)
        setLFWeight(coast, fRarePredatorSaltKeta, 0.25)
        setLFWeight(coast, fRarePredatorSaltMorayStarry, 0.17)
        setLFWeight(coast, fRarePredatorSaltWahoo, 0.15)
        setLFWeight(coast, fEpicPredatorSaltLososAtlantic, 0.1)
        setLFWeight(coast, fEpicPredatorSaltKatran, 0.07)
        setLFWeight(coast, fEpicPredatorSaltMorayEuropean, 0.05)
        setLFWeight(coast, fEpicPredatorSaltParusnik, 0.04)
        setLFWeight(coast, fEpicPredatorSaltBlueKaranks, 0.04)
        setLFWeight(coast, fEpicPredatorSaltBigBarracuda, 0.03)
        setLFWeight(coast, fMythicPredatorSaltKonger, 0.05)
        setLFWeight(coast, fMythicPredatorSaltCubera, 0.04)
        setLFWeight(coast, fLegendaryPredatorSaltBeluga, 0.02)
        setLFWeight(coast, fLegendaryPredatorSaltTarpon, 0.02)

        // Русло Амазонки мирные
        setLFWeight(amazon, fCommonPeaceFreshNeonTetra,0.75)
        setLFWeight(amazon, fCommonPeaceFreshProhilodus,0.65)
        setLFWeight(amazon, fCommonPeaceFreshOtocinklyus,0.60)
        setLFWeight(amazon, fCommonPeaceFreshTetraRodostomus,0.55)
        setLFWeight(amazon, fCommonPeaceFreshBlackNeon,0.52)
        setLFWeight(amazon, fCommonPeaceFreshKarnegiellaMermer,0.50)
        setLFWeight(amazon, fCommonPeaceFreshPenguinTetra,0.46)
        setLFWeight(amazon, fCommonPeaceFreshEmberTetra,0.42)
        setLFWeight(amazon, fCommonPeaceFreshNannostomusMargin,0.40)
        setLFWeight(amazon, fCommonPeaceFreshLemonTetra,0.40)
        setLFWeight(amazon, fUncommonPeaceFreshAncistrus,0.6)
        setLFWeight(amazon, fUncommonPeaceFreshTernecia,0.5)
        setLFWeight(amazon, fUncommonPeaceFreshPacuBlack,0.4)
        setLFWeight(amazon, fUncommonPeaceFreshLeporinus,0.33)
        setLFWeight(amazon, fUncommonPeaceFreshCorySterbai,0.3)
        setLFWeight(amazon, fUncommonPeaceFreshTarakatum,0.28)
        setLFWeight(amazon, fUncommonPeaceFreshMetynnis,0.25)
        setLFWeight(amazon, fRarePeaceFreshRamiresi, 0.25)
        setLFWeight(amazon, fRarePeaceFreshRedPacu,0.24)
        setLFWeight(amazon, fRarePeaceFreshPterigopliht,0.22)
        setLFWeight(amazon, fEpicPeaceFreshPacuBrown, 0.1)
        setLFWeight(amazon, fEpicPeaceFreshDiscus, 0.08)

        // Русло Амазонки хищные
        setLFWeight(amazon, fCommonPredatorFreshMecherotCommon, 0.9)
        setLFWeight(amazon, fCommonPredatorFreshTatia, 0.8)
        setLFWeight(amazon, fCommonPredatorFreshMesonauta, 0.7)
        setLFWeight(amazon, fUncommonPredatorFreshPiranhaRed, 0.5)
        setLFWeight(amazon, fUncommonPredatorFreshGymnotus, 0.45)
        setLFWeight(amazon, fUncommonPredatorFreshPimelodus, 0.4)
        setLFWeight(amazon, fUncommonPredatorFreshSeverum, 0.4)
        setLFWeight(amazon, fRarePredatorFreshOscar, 0.35)
        setLFWeight(amazon, fRarePredatorFreshMecherotPyatnistiy, 0.32)
        setLFWeight(amazon, fRarePredatorFreshSchuchyaCihlida, 0.3)
        setLFWeight(amazon, fRarePredatorFreshBicuda, 0.3)
        setLFWeight(amazon, fRarePredatorFreshPiranhaBlack, 0.25)
        setLFWeight(amazon, fEpicPredatorFreshPeacockOkun, 0.1)
        setLFWeight(amazon, fEpicPredatorFreshElectricEel, 0.08)
        setLFWeight(amazon, fEpicPredatorFreshBlackKnife, 0.07)
        setLFWeight(amazon, fEpicPredatorFreshBrachyplatistomaTiger, 0.65)
        setLFWeight(amazon, fEpicPredatorFreshRedTailSom, 0.06)
        setLFWeight(amazon, fEpicPredatorFreshSomVeslonosiy, 0.05)
        setLFWeight(amazon, fEpicPredatorFreshAimara, 0.05)
        setLFWeight(amazon, fMythicPredatorFreshZungaro, 0.04)
        setLFWeight(amazon, fMythicPredatorFreshSkatMotoro, 0.04)
        setLFWeight(amazon, fMythicPredatorFreshPayara,0.35)
        setLFWeight(amazon, fLegendaryPredatorFreshPiraiba, 0.03)
        setLFWeight(amazon, fLegendaryPredatorFreshArapaima, 0.02)

        // Игапо, затопленный лес мирные
        setLFWeight(igapo, fCommonPeaceFreshBlackNeon,0.92)
        setLFWeight(igapo, fCommonPeaceFreshTetraRodostomus,0.9)
        setLFWeight(igapo, fCommonPeaceFreshKarnegiellaMermer,0.8)
        setLFWeight(igapo, fCommonPeaceFreshCardinalTetra,0.75)
        setLFWeight(igapo, fCommonPeaceFreshEmberTetra,0.70)
        setLFWeight(igapo, fCommonPeaceFreshNannostomus,0.70)
        setLFWeight(igapo, fCommonPeaceFreshOtocinklyus,0.65)
        setLFWeight(igapo, fCommonPeaceFreshNannostomusMargin,0.65)
        setLFWeight(igapo, fCommonPeaceFreshPenguinTetra,0.62)
        setLFWeight(igapo, fCommonPeaceFreshLemonTetra,0.55)
        setLFWeight(igapo, fUncommonPeaceFreshCorySterbai,0.5)
        setLFWeight(igapo, fUncommonPeaceFreshScalaria,0.5)
        setLFWeight(igapo, fUncommonPeaceFreshCoridorusPanda,0.45)
        setLFWeight(igapo, fUncommonPeaceFreshAgassisa,0.35)
        setLFWeight(igapo, fUncommonPeaceFreshTarakatum,0.32)
        setLFWeight(igapo, fUncommonPeaceFreshPacuBlack,0.3)
        setLFWeight(igapo, fUncommonPeaceFreshMetynnis,0.25)
        setLFWeight(igapo, fUncommonPeaceFreshLeporinus, 0.22)
        setLFWeight(igapo, fRarePeaceFreshRamiresi, 0.2)
        setLFWeight(igapo, fRarePeaceFreshRedPacu,0.2)
        setLFWeight(igapo, fRarePeaceFreshPterigopliht,0.18)
        setLFWeight(igapo, fEpicPeaceFreshDiscus, 0.1)
        setLFWeight(igapo, fEpicPeaceFreshAltum,0.07)
        setLFWeight(igapo, fEpicPeaceFreshPacuBrown, 0.06)

        // Игапо, затопленный лес хищные
        setLFWeight(igapo, fCommonPredatorFreshTatia, 0.9)
        setLFWeight(igapo, fCommonPredatorFreshMecherotCommon, 0.7)
        setLFWeight(igapo, fCommonPredatorFreshMesonauta, 0.6)
        setLFWeight(igapo, fUncommonPredatorFreshPiranhaRed, 0.5)
        setLFWeight(igapo, fUncommonPredatorFreshGymnotus, 0.45)
        setLFWeight(igapo, fUncommonPredatorFreshPimelodus, 0.4)
        setLFWeight(igapo, fUncommonPredatorFreshSeverum, 0.35)
        setLFWeight(igapo, fRarePredatorFreshOscar, 0.25)
        setLFWeight(igapo, fRarePredatorFreshLeafFish, 0.2)
        setLFWeight(igapo, fRarePredatorFreshPiranhaBlack, 0.18)
        setLFWeight(igapo, fRarePredatorFreshSchuchyaCihlida, 0.5)
        setLFWeight(igapo, fRarePredatorFreshBicuda, 0.4)
        setLFWeight(igapo, fEpicPredatorFreshElectricEel, 0.08)
        setLFWeight(igapo, fEpicPredatorFreshBlackKnife, 0.07)
        setLFWeight(igapo, fEpicPredatorFreshPeacockOkun, 0.06)
        setLFWeight(igapo, fEpicPredatorFreshAimara, 0.06)
        setLFWeight(igapo, fEpicPredatorFreshSomVeslonosiy, 0.05)
        setLFWeight(igapo, fEpicPredatorFreshRedTailSom, 0.05)
        setLFWeight(igapo, fEpicPredatorFreshTigerPseudoplatistoma, 0.05)
        setLFWeight(igapo, fMythicPredatorFreshSkatMotoro, 0.04)
        setLFWeight(igapo, fMythicPredatorFreshZungaro, 0.03)
        setLFWeight(igapo, fMythicPredatorFreshPayara,0.02)
        setLFWeight(igapo, fLegendaryPredatorFreshBlackArowana, 0.02)

        // Мангровые заросли мирные
        setLFWeight(mangrove, fCommonPeaceSaltTropicAnchous, 0.9)
        setLFWeight(mangrove, fCommonPeaceSaltStainedKefal, 0.8)
        setLFWeight(mangrove, fCommonPeaceSaltSardinaIndian, 0.8)
        setLFWeight(mangrove, fCommonPeaceSaltClownfish, 0.9)
        setLFWeight(mangrove, fCommonPeaceSaltMangroveMullet, 0.8)
        setLFWeight(mangrove, fCommonPeaceSaltReefChromis, 0.7)
        setLFWeight(mangrove, fCommonPeaceSaltDamselfishYellowtail, 0.7)
        setLFWeight(mangrove, fCommonPeaceSaltSeahorse, 0.6)
        setLFWeight(mangrove, fUncommonPeaceSaltTilyapiaMozambik, 0.5)
        setLFWeight(mangrove, fUncommonPeaceSaltParrotFish, 0.45)
        setLFWeight(mangrove, fUncommonPeaceSaltSergeantMajor, 0.45)
        setLFWeight(mangrove, fUncommonPeaceSaltCleanerWrasse, 0.4)
        setLFWeight(mangrove, fUncommonPeaceSaltBarabulkaTropic, 0.4)
        setLFWeight(mangrove, fUncommonPeaceSaltMoorishIdol, 0.35)
        setLFWeight(mangrove, fUncommonPeaceSaltBannerfishLongfin, 0.35)
        setLFWeight(mangrove, fUncommonPeaceSaltSurgeonPowderBlue, 0.3)
        setLFWeight(mangrove, fRarePeaceSaltRabbitfishBlotched, 0.22)
        setLFWeight(mangrove, fRarePeaceSaltGoldenSigan, 0.2)
        setLFWeight(mangrove, fRarePeaceSaltSurgeonClown, 0.18)
        setLFWeight(mangrove, fRarePeaceSaltRoyalGramma, 0.22)
        setLFWeight(mangrove, fRarePeaceSaltRoyalAngel, 0.2)
        setLFWeight(mangrove, fEpicPeaceSaltMandarinFish, 0.08)
        setLFWeight(mangrove, fEpicPeaceSaltMilkfish, 0.08)

        // Мангровые заросли хищные
        setLFWeight(mangrove, fCommonPredatorSaltMangroveJack, 0.9)
        setLFWeight(mangrove, fCommonPredatorSaltReefScorpionfish, 0.7)
        setLFWeight(mangrove, fCommonPredatorSaltStripedTrevally, 0.6)
        setLFWeight(mangrove, fUncommonPredatorSaltBychokMangroves, 0.5)
        setLFWeight(mangrove, fUncommonPredatorSaltReefGrouper, 0.45)
        setLFWeight(mangrove, fUncommonPredatorSaltSeaSargan, 0.4)
        setLFWeight(mangrove, fUncommonPredatorSaltMangroveNeedlefish, 0.4)
        setLFWeight(mangrove, fUncommonPredatorSaltBlacktipReefShark, 0.18)
        setLFWeight(mangrove, fUncommonPredatorSaltSeaSom, 0.25)
        setLFWeight(mangrove, fRarePredatorSaltLionfish, 0.24)
        setLFWeight(mangrove, fRarePredatorSaltTrumpetfish, 0.22)
        setLFWeight(mangrove, fRarePredatorSaltSnook, 0.20)
        setLFWeight(mangrove, fRarePredatorSaltMorayStarry, 0.2)
        setLFWeight(mangrove, fRarePredatorSaltMangrovesLucian, 0.15)
        setLFWeight(mangrove, fEpicPredatorSaltBarramundi, 0.08)
        setLFWeight(mangrove, fEpicPredatorSaltBlueKaranks, 0.06)
        setLFWeight(mangrove, fMythicPredatorSaltMorayGiant,  0.05)
        setLFWeight(mangrove, fMythicPredatorSaltBlackSnook, 0.045)
        setLFWeight(mangrove, fMythicPredatorSaltCubera, 0.04)
        setLFWeight(mangrove, fLegendaryPredatorSaltTarpon, 0.02)

        // Коралловые отмели мирные
        setLFWeight(coralFlats, fCommonPeaceSaltBlueHrisiptera, 0.9)
        setLFWeight(coralFlats, fCommonPeaceSaltClownfish, 0.9)
        setLFWeight(coralFlats, fCommonPeaceSaltFusilerYellowTail, 0.85)
        setLFWeight(coralFlats, fCommonPeaceSaltReefChromis, 0.85)
        setLFWeight(coralFlats, fCommonPeaceSaltDamselfishYellowtail, 0.8)
        setLFWeight(coralFlats, fCommonPeaceSaltSeahorse, 0.55)
        setLFWeight(coralFlats, fUncommonPeaceSaltSergeantMajor, 0.55)
        setLFWeight(coralFlats, fUncommonPeaceSaltMoorishIdol, 0.53)
        setLFWeight(coralFlats, fUncommonPeaceSaltBannerfishLongfin, 0.52)
        setLFWeight(coralFlats, fUncommonPeaceSaltSurgeonPowderBlue, 0.5)
        setLFWeight(coralFlats, fUncommonPeaceSaltCleanerWrasse, 0.5)
        setLFWeight(coralFlats, fUncommonPeaceSaltBarabulkaTropic, 0.5)
        setLFWeight(coralFlats, fUncommonPeaceSaltButterlyThreadnose, 0.5)
        setLFWeight(coralFlats, fUncommonPeaceSaltParrotFish, 0.45)
        setLFWeight(coralFlats, fRarePeaceSaltGoldenSigan, 0.3)
        setLFWeight(coralFlats, fRarePeaceSaltRabbitfishBlotched, 0.28)
        setLFWeight(coralFlats, fRarePeaceSaltRoyalGramma, 0.28)
        setLFWeight(coralFlats, fRarePeaceSaltRoyalAngel, 0.26)
        setLFWeight(coralFlats, fRarePeaceSaltBlueHirurg, 0.25)
        setLFWeight(coralFlats, fRarePeaceSaltSurgeonClown, 0.24)
        setLFWeight(coralFlats, fEpicPeaceSaltMandarinFish, 0.1)
        setLFWeight(coralFlats, fEpicPeaceSaltEmperorAngel, 0.08)

        // Коралловые отмели хищные
        setLFWeight(coralFlats, fCommonPredatorSaltMangroveJack, 0.8)
        setLFWeight(coralFlats, fCommonPredatorSaltReefScorpionfish, 0.75)
        setLFWeight(coralFlats, fCommonPredatorSaltStripedBarracuda, 0.6)
        setLFWeight(coralFlats, fCommonPredatorSaltStripedTrevally, 0.55)
        setLFWeight(coralFlats, fUncommonPredatorSaltReefGrouper, 0.55)
        setLFWeight(coralFlats, fUncommonPredatorSaltBlacktipReefShark, 0.2)
        setLFWeight(coralFlats, fRarePredatorSaltSpanishSkumbria, 0.5)
        setLFWeight(coralFlats, fRarePredatorSaltLionfish, 0.3)
        setLFWeight(coralFlats, fRarePredatorSaltTrumpetfish, 0.25)
        setLFWeight(coralFlats, fRarePredatorSaltAlbula, 0.25)
        setLFWeight(coralFlats, fRarePredatorSaltTitanSpinorog, 0.22)
        setLFWeight(coralFlats, fRarePredatorSaltMorayStarry, 0.2)
        setLFWeight(coralFlats, fRarePredatorSaltMangrovesLucian, 0.17)
        setLFWeight(coralFlats, fEpicPredatorSaltPermit, 0.08)
        setLFWeight(coralFlats, fEpicPredatorSaltBigBarracuda, 0.06)
        setLFWeight(coralFlats, fEpicPredatorSaltCoralGrouper, 0.06)
        setLFWeight(coralFlats, fMythicPredatorSaltNapoleonFish, 0.045)
        setLFWeight(coralFlats, fMythicPredatorSaltCubera, 0.04)
        setLFWeight(coralFlats, fMythicPredatorSaltMorayGiant,  0.03)
        setLFWeight(coralFlats, fLegendaryPredatorSaltGiantKaranks, 0.02)

        // Фьорд мирные
        setLFWeight(fjord, fCommonPeaceSaltAnchous, 0.9)
        setLFWeight(fjord, fCommonPeaceSaltMoiva, 0.8)
        setLFWeight(fjord, fCommonPeaceSaltKilka, 0.85)
        setLFWeight(fjord, fCommonPeaceSaltSeld, 0.7)
        setLFWeight(fjord, fCommonPeaceSaltSardina, 0.7)
        setLFWeight(fjord, fCommonPredatorSaltPacificOceanPerch, 0.65)
        setLFWeight(fjord, fCommonPeaceSaltPacificHerring, 0.8)
        setLFWeight(fjord, fCommonPeaceSaltTaran, 0.55)
        setLFWeight(fjord, fUncommonPeaceSaltKambala, 0.5)
        setLFWeight(fjord, fUncommonPeaceSaltSaira, 0.45)
        setLFWeight(fjord, fUncommonPeaceSaltPiksha, 0.35)
        setLFWeight(fjord, fRarePeaceSaltVyrezub, 0.25)
        setLFWeight(fjord, fEpicPeaceSaltTurbo, 0.08)

        // Фьорд хищные
        setLFWeight(fjord, fCommonPredatorSaltBychok, 0.9)
        setLFWeight(fjord, fCommonPredatorSaltKoryushka, 0.8)
        setLFWeight(fjord, fUncommonPredatorSaltSaida, 0.55)
        setLFWeight(fjord, fUncommonPredatorSaltMerlang, 0.4)
        setLFWeight(fjord, fUncommonPredatorSaltAtlanticSkumbria, 0.35)
        setLFWeight(fjord, fRarePredatorSaltTreska, 0.5)
        setLFWeight(fjord, fRarePredatorSaltSeaForel, 0.35)
        setLFWeight(fjord, fRarePredatorSaltGorbusha, 0.35)
        setLFWeight(fjord, fRarePredatorSaltKeta, 0.3)
        setLFWeight(fjord, fEpicPredatorSaltLososAtlantic, 0.1)
        setLFWeight(fjord, fEpicPredatorSaltKatran, 0.07)
        setLFWeight(fjord, fMythicPredatorSaltWolffish, 0.04)
        setLFWeight(fjord, fMythicPredatorSaltKonger, 0.04)
        setLFWeight(fjord, fLegendaryPredatorSaltPaltus, 0.02)

        // Открытый океан мирные
        setLFWeight(openOcean, fCommonPeaceSaltAnchous, 0.9)
        setLFWeight(openOcean, fCommonPeaceSaltSardina, 0.75)
        setLFWeight(openOcean, fCommonPeaceSaltSeld, 0.7)
        setLFWeight(openOcean, fCommonPeaceSaltPacificHerring, 0.7)
        setLFWeight(openOcean, fCommonPeaceSaltKilka, 0.6)
        setLFWeight(openOcean, fCommonPeaceSaltMoiva, 0.6)
        setLFWeight(openOcean, fCommonPeaceSaltTropicAnchous, 0.5)
        setLFWeight(openOcean, fCommonPeaceSaltSardinaIndian, 0.45)
        setLFWeight(openOcean, fUncommonPeaceSaltSaira, 0.45)
        setLFWeight(openOcean, fUncommonPeaceSaltFlyFish, 0.35)
        setLFWeight(openOcean, fEpicPeaceSaltMoonFish, 0.06)
        setLFWeight(openOcean, fLegendaryPeaceSaltSeldyanoyKorol, 0.02)

        // Открытый океан хищные
        setLFWeight(openOcean, fCommonPredatorSaltStavrida, 0.85)
        setLFWeight(openOcean, fCommonPredatorSaltPacificOceanPerch, 0.7)
        setLFWeight(openOcean, fCommonPredatorSaltStripedBarracuda, 0.5)
        setLFWeight(openOcean, fCommonPredatorSaltStripedTrevally, 0.5)
        setLFWeight(openOcean, fUncommonPredatorSaltSaida, 0.55)
        setLFWeight(openOcean, fUncommonPredatorSaltAtlanticSkumbria, 0.5)
        setLFWeight(openOcean, fUncommonPredatorSaltMerlang, 0.4)
        setLFWeight(openOcean, fUncommonPredatorSaltSeaSargan, 0.4)
        setLFWeight(openOcean, fUncommonPredatorSaltBlacktipReefShark, 0.18)
        setLFWeight(openOcean, fRarePredatorSaltDorado, 0.4)
        setLFWeight(openOcean, fRarePredatorSaltAlbakor, 0.25)
        setLFWeight(openOcean, fRarePredatorSaltTreska, 0.25)
        setLFWeight(openOcean, fRarePredatorSaltWahoo, 0.2)
        setLFWeight(openOcean, fEpicPredatorSaltParusnik, 0.1)
        setLFWeight(openOcean, fEpicPredatorSaltSwordFish, 0.09)
        setLFWeight(openOcean, fEpicPredatorSaltKatran, 0.07)
        setLFWeight(openOcean, fEpicPredatorSaltAkulaMako, 0.06)
        setLFWeight(openOcean, fMythicPredatorSaltWolffish, 0.04)
        setLFWeight(openOcean, fMythicPredatorSaltYellowTunec, 0.35)
        setLFWeight(openOcean, fLegendaryPredatorSaltBlueMarlin, 0.02)
        setLFWeight(openOcean, fLegendaryPredatorSaltBlueTunec, 0.02)


        if (missingOnly) return
        // --- Lures ---
        val presnMir = upsertLure("Пресная мирная", false, "fresh")
        upsertLure("Пресная хищная", true, "fresh")
        upsertLure("Морская мирная", false, "salt")
        upsertLure("Морская хищная", true, "salt")
        upsertLure("Пресная мирная+", false, "fresh", 1.0)
        upsertLure("Пресная хищная+", true, "fresh", 1.0)
        upsertLure("Морская мирная+", false, "salt", 1.0)
        upsertLure("Морская хищная+", true, "salt", 1.0)

        // default lure
        Users.update({ Users.currentLureId.isNull() }) { it[Users.currentLureId] = presnMir }
    }

    private fun migrateCoins() {
        val needsMigration = Catches
            .slice(Catches.id)
            .select { Catches.coins.isNull() }
            .limit(1)
            .map { it[Catches.id] }
            .isNotEmpty()

        if (!needsMigration) return

        val zone = ZoneId.systemDefault()
        val tierByLocation = Locations.balanceTiers()

        val dailyTotals = mutableMapOf<Long, MutableMap<LocalDate, Long>>()
        val processedUsers = mutableSetOf<Long>()

        val catchesToMigrate = (Catches innerJoin Fish innerJoin Locations)
            .slice(
                Catches.id,
                Catches.userId,
                Catches.weight,
                Catches.locationId,
                Catches.createdAt,
                Fish.rarity,
                Fish.water,
            )
            .select { Catches.coins.isNull() }
            .orderBy(
                Catches.userId to SortOrder.ASC,
                Catches.createdAt to SortOrder.ASC,
                Catches.id to SortOrder.ASC,
            )

        catchesToMigrate.forEach { row ->
            val userId = row[Catches.userId].value
            val locationId = row[Catches.locationId].value
            val rarity = row[Fish.rarity]
            val water = row[Fish.water]
            val weight = row[Catches.weight]
            val createdAt = row[Catches.createdAt]
            val tier = tierByLocation[locationId] ?: 0.0
            val localDate = createdAt.atZone(zone).toLocalDate()
            val earnedBefore = dailyTotals
                .getOrPut(userId) { mutableMapOf() }
                .getOrDefault(localDate, 0L)
            val coinsAwarded = CoinCalculator.computeCoins(
                weight,
                rarity,
                tier,
                water,
                earnedBefore.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
            dailyTotals[userId]!![localDate] = earnedBefore + coinsAwarded
            processedUsers += userId
            Catches.update({ Catches.id eq row[Catches.id].value }) {
                it[Catches.coins] = coinsAwarded
            }
        }

        val sumExpr = Catches.coins.sum()
        if (sumExpr == null) {
            processedUsers.forEach { userId ->
                Users.update({ Users.id eq userId }) {
                    it[Users.coins] = 0L
                }
            }
            return
        }
        val totals = Catches
            .slice(Catches.userId, sumExpr)
            .select { Catches.coins.isNotNull() }
            .groupBy(Catches.userId)
            .associate { row ->
                val total = row[sumExpr] ?: 0
                row[Catches.userId].value to total.toLong()
            }

        totals.forEach { (userId, total) ->
            Users.update({ Users.id eq userId }) {
                it[Users.coins] = total
            }
        }

        processedUsers.filterNot { it in totals }.forEach { userId ->
            Users.update({ Users.id eq userId }) {
                it[Users.coins] = 0L
            }
        }
    }

    private fun seedAchievements() {
        service.AchievementService.seed()
    }
}

// Table definitions

object Users : LongIdTable() {
    val tgId = long("tg_id").nullable().uniqueIndex()
    val firstName = varchar("first_name", 100).nullable()
    val lastName = varchar("last_name", 100).nullable()
    val username = varchar("username", 100).nullable()
    val nickname = varchar("nickname", 100).nullable()
    val language = varchar("language", 10).default("en")
    val registrationSource = varchar("registration_source", 100).nullable()
    val level = integer("level")
    val xp = integer("xp")
    val coins = long("coins").default(0L)
    val totalCaughtKg = double("total_caught_kg").default(0.0)
    val createdAt = timestamp("created_at")
    val lastSeenAt = timestamp("last_seen_at").nullable()
    val lastDailyAt = timestamp("last_daily_at").nullable()
    val dailyStreak = integer("daily_streak").default(0)
    val currentLocationId = reference("current_location_id", Locations).nullable()
    val currentEventId = reference("current_event_id", SpecialEvents).nullable()
    val currentLureId = reference("current_lure_id", Lures).nullable()
    val currentRodId = reference("current_rod_id", Rods).nullable()
    val castLureId = reference("cast_lure_id", Lures).nullable()
    val activeFishingCastId = uuid("active_fishing_cast_id").nullable()
    val isCasting = bool("is_casting").default(false)
    val lastCastAt = timestamp("last_cast_at").nullable()
    val autoFishUntil = timestamp("auto_fish_until").nullable()
    val referredBy = reference("referred_by", Users).nullable()
    val canReceiveNotifications = bool("can_receive_notifications").default(true)
}

object AuthIdentities : LongIdTable() {
    val userId = reference("user_id", Users)
    val provider = varchar("provider", 50)
    val subject = varchar("subject", 255)
    val email = varchar("email", 255).nullable()
    val emailVerified = bool("email_verified").default(false)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val lastLoginAt = timestamp("last_login_at").nullable()

    init {
        uniqueIndex(provider, subject)
        uniqueIndex(userId, provider)
    }
}

object PasswordCredentials : LongIdTable() {
    val userId = reference("user_id", Users).uniqueIndex()
    val login = varchar("login", 100).uniqueIndex()
    val passwordHash = varchar("password_hash", 255)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }
}

object AuthSessions : Table() {
    val id = varchar("session_id", 64)
    val userId = reference("user_id", Users)
    val refreshTokenHash = varchar("refresh_token_hash", 128)
    val expiresAt = timestamp("expires_at")
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val deviceInfo = varchar("device_info", 255).nullable()

    override val primaryKey = PrimaryKey(id)
}

object AuthLoginAttempts : LongIdTable() {
    /** Throttling scope ("login"); the identifier is stored only as an HMAC-SHA256 digest. */
    val scope = varchar("scope", 32)
    val subjectHash = varchar("subject_hash", 64)
    val attemptedAt = timestamp("attempted_at").clientDefault { Instant.now() }
}

object BrowserSessions : Table() {
    /** SHA-256 of the opaque cookie secret; the raw token is never stored. */
    val id = varchar("session_hash", 64)
    val userId = reference("user_id", Users)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val lastSeenAt = timestamp("last_seen_at").clientDefault { Instant.now() }
    val idleExpiresAt = timestamp("idle_expires_at")
    val absoluteExpiresAt = timestamp("absolute_expires_at")
    val userAgent = varchar("user_agent", 255).nullable()
    val rotatedTo = varchar("rotated_to", 64).nullable()
    val revokedAt = timestamp("revoked_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

object TelegramOidcStates : Table() {
    val id = varchar("id", 64)
    val kind = varchar("kind", 16)
    val requesterUserId = reference("requester_user_id", Users).nullable()
    /** SHA-256 of the browser binding cookie set before redirecting to Telegram. */
    val bindingHash = varchar("binding_hash", 64)
    /** PKCE S256 code verifier (server-side only). */
    val codeVerifier = varchar("code_verifier", 128)
    val nonce = varchar("nonce", 128)
    val refToken = varchar("ref_token", 128).nullable()
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val expiresAt = timestamp("expires_at")
    val consumedAt = timestamp("consumed_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

object AccountLinkSessions : Table() {
    val id = varchar("id", 64)
    val purpose = varchar("purpose", 32)
    val status = varchar("status", 20).default("pending")
    val requesterUserId = reference("requester_user_id", Users).nullable()
    val resolvedUserId = reference("resolved_user_id", Users).nullable()
    val telegramUserId = long("telegram_user_id").nullable()
    val telegramUsername = varchar("telegram_username", 100).nullable()
    val errorCode = varchar("error_code", 100).nullable()
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val expiresAt = timestamp("expires_at")
    val completedAt = timestamp("completed_at").nullable()
    val consumedAt = timestamp("consumed_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

object SubscriptionNotifications : LongIdTable() {
    val userId = reference("user_id", Users)
    val expiresAt = timestamp("expires_at")
    val type = varchar("type", 20) // "3-day", "1-day"
    val sentAt = timestamp("sent_at").clientDefault { Instant.now() }

    init {
        uniqueIndex(userId, expiresAt, type)
    }
}

object Locations : LongIdTable() {
    val name = varchar("name", 100)
    val unlockKg = double("unlock_kg").default(0.0)
    val sizeMultiplier = double("size_multiplier").default(1.0)
    val specialEventId = long("special_event_id").nullable().index()
    val castZoneJson = text("cast_zone_json").nullable()

    // Closed test worlds set every unlock threshold to zero.
    val progressionOrder = arrayOf(unlockKg to SortOrder.ASC, sizeMultiplier to SortOrder.ASC, id to SortOrder.ASC)

    // Lotus Lake sits halfway between two tiers without changing existing rewards or escape rates.
    fun balanceTiers(): Map<Long, Double> {
        var nextTier = 0.0
        return select(id, name).where { specialEventId.isNull() }
            .orderBy(*progressionOrder)
            .associate { row ->
                val tier = if (nextTier > 0.0 && row[name] == "Озеро лотосов") nextTier - 0.5 else nextTier++
                row[id].value to tier
            }
    }
}

object Fish : LongIdTable() {
    val name = varchar("name", 100)
    val rarity = varchar("rarity", 50)
    val meanKg = double("mean_kg")
    val varKg = double("var_kg")
    val predator = bool("predator").default(false)
    val water = varchar("water", 20).default("fresh")
}

object Lures : LongIdTable() {
    // Legacy rows retain their names and IDs until the inventory migration.
    val code = varchar("code", 64).nullable().uniqueIndex("lures_catalog_code")
    val kind = varchar("kind", 16).default("legacy")
    val name = varchar("name", 100)
    val priceStars = integer("price_stars").nullable()
    val modsJson = text("mods_json")
    val predator = bool("predator").default(false)
    val water = varchar("water", 20).default("fresh")
    val rarityBonus = double("rarity_bonus").default(0.0)
}

object Rods : LongIdTable() {
    val code = varchar("code", 50).uniqueIndex()
    val name = varchar("name", 100)
    val priceStars = integer("price_stars").nullable()
    val modsJson = text("mods_json")
    val unlockKg = double("unlock_kg").default(0.0)
    val bonusWater = varchar("bonus_water", 20).nullable()
    val bonusPredator = bool("bonus_predator").nullable()
}

object InventoryLures : Table() {
    val userId = reference("user_id", Users)
    val lureId = reference("lure_id", Lures)
    val qty = integer("qty")
    override val primaryKey = PrimaryKey(userId, lureId)
}

object InventoryRods : Table() {
    val userId = reference("user_id", Users)
    val rodId = reference("rod_id", Rods)
    val qty = integer("qty")
    override val primaryKey = PrimaryKey(userId, rodId)
}

object Catches : LongIdTable() {
    val userId = reference("user_id", Users)
    val fishId = reference("fish_id", Fish)
    val weight = double("weight")
    val locationId = reference("location_id", Locations)
    val createdAt = timestamp("created_at")
    val coins = integer("coins").nullable()
}

object DurableFishingCasts : Table("durable_fishing_casts") {
    val castId = uuid("cast_id")
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val operationKey = uuid("operation_key")
    val startFingerprint = varchar("start_fingerprint", 64)
    val startJson = text("start_json")
    val hookFingerprint = varchar("hook_fingerprint", 64).nullable()
    val hookJson = text("hook_json").nullable()
    val finalFingerprint = varchar("final_fingerprint", 64).nullable()
    val finalJson = text("final_json").nullable()
    val startedAt = timestamp("started_at")
    val updatedAt = timestamp("updated_at").index()

    override val primaryKey = PrimaryKey(castId)

    init { uniqueIndex(userId, operationKey) }
}

object PendingCatches : Table() {
    val userId = reference("user_id", Users)
    val fishId = reference("fish_id", Fish)
    val weight = double("weight")
    val locationId = reference("location_id", Locations)
    val lureId = reference("lure_id", Lures)
    val waitSeconds = integer("wait_seconds")
    val reactionTime = double("reaction_time")
    val autoCatch = bool("auto_catch")
    val createdAt = timestamp("created_at")
    override val primaryKey = PrimaryKey(userId)
}

object LocationFishWeights : Table() {
    val locationId = reference("location_id", Locations)
    val fishId = reference("fish_id", Fish)
    val weight = double("weight")
    override val primaryKey = PrimaryKey(locationId, fishId)
}

object Payments : LongIdTable() {
    val userId = reference("user_id", Users)
    val packageId = varchar("package_id", 100)
    val providerChargeId = varchar("provider_charge_id", 255).nullable()
    val telegramChargeId = varchar("telegram_charge_id", 255)
    val amount = integer("amount").default(0)
    val currency = varchar("currency", 16).default("XTR")
    val refunded = bool("refunded").default(false)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object PaySupportRequests : LongIdTable() {
    val userId = reference("user_id", Users)
    val paymentId = reference("payment_id", Payments).nullable()
    val reason = text("reason")
    val status = varchar("status", 20)
    val adminMessage = text("admin_message").nullable()
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object AccountDeletionRequests : LongIdTable() {
    val userId = reference("user_id", Users).nullable()
    val requestedLogin = varchar("requested_login", 100).nullable()
    val authProvider = varchar("auth_provider", 50).nullable()
    val contact = varchar("contact", 255)
    val note = text("note").nullable()
    val status = varchar("status", 20).default("pending")
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object Tournaments : LongIdTable() {
    val nameRu = varchar("name_ru", 100)
    val nameEn = varchar("name_en", 100)
    val startTime = timestamp("start_time")
    val endTime = timestamp("end_time")
    val fish = varchar("fish", 100).nullable()
    val location = varchar("location", 100).nullable()
    val metric = varchar("metric", 20)
    val prizePlaces = integer("prize_places")
    val prizesJson = text("prizes_json")
}

object SpecialEvents : LongIdTable() {
    val nameRu = varchar("name_ru", 100)
    val nameEn = varchar("name_en", 100)
    val startTime = timestamp("start_time")
    val endTime = timestamp("end_time")
    val imagePath = varchar("image_path", 255).nullable()
    val castMinX = double("cast_min_x").default(0.14)
    val castMaxX = double("cast_max_x").default(0.86)
    val castFarY = double("cast_far_y").default(0.47)
    val castNearY = double("cast_near_y").default(0.78)
    val weightPrizePlaces = integer("weight_prize_places").default(0)
    val countPrizePlaces = integer("count_prize_places").default(0)
    val fishPrizePlaces = integer("fish_prize_places").default(0)
    val weightPrizesJson = text("weight_prizes_json").default("[]")
    val countPrizesJson = text("count_prizes_json").default("[]")
    val fishPrizesJson = text("fish_prizes_json").default("[]")
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object SpecialEventFish : Table() {
    val eventId = reference("event_id", SpecialEvents)
    val fishId = reference("fish_id", Fish)
    val weight = double("weight")

    override val primaryKey = PrimaryKey(eventId, fishId)
}

object SpecialEventUserProgress : LongIdTable() {
    val eventId = reference("event_id", SpecialEvents)
    val userId = reference("user_id", Users)
    val clubId = reference("club_id", Clubs)
    val totalWeight = double("total_weight").default(0.0)
    val totalCount = integer("total_count").default(0)
    val active = bool("active").default(true)
    val startedAt = timestamp("started_at").clientDefault { Instant.now() }
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }
}

object SpecialEventClubProgress : Table() {
    val eventId = reference("event_id", SpecialEvents)
    val clubId = reference("club_id", Clubs)
    val totalWeight = double("total_weight").default(0.0)
    val totalCount = integer("total_count").default(0)
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }

    override val primaryKey = PrimaryKey(eventId, clubId)
}

object SpecialEventCatches : LongIdTable() {
    val eventId = reference("event_id", SpecialEvents)
    val progressId = reference("progress_id", SpecialEventUserProgress).nullable()
    val userId = reference("user_id", Users)
    val clubId = reference("club_id", Clubs).nullable()
    val catchId = reference("catch_id", Catches).nullable()
    val fishId = reference("fish_id", Fish)
    val weight = double("weight")
    val rarity = varchar("rarity", 50)
    val rarityRank = integer("rarity_rank").default(0)
    val createdAt = timestamp("created_at")
}

object SpecialEventPrizes : LongIdTable() {
    val eventId = reference("event_id", SpecialEvents)
    val userId = reference("user_id", Users)
    val category = varchar("category", 20)
    val rank = integer("rank")
    val packageId = varchar("package_id", 100)
    val qty = integer("qty").default(1)
    val claimed = bool("claimed").default(false)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object SpecialEventRewardRuns : Table() {
    val eventId = reference("event_id", SpecialEvents)
    val category = varchar("category", 20)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }

    override val primaryKey = PrimaryKey(eventId, category)
}

object UserPrizes : LongIdTable() {
    val userId = reference("user_id", Users)
    val tournamentId = reference("tournament_id", Tournaments)
    val packageId = varchar("package_id", 100)
    val qty = integer("qty").default(1)
    val rank = integer("rank").default(0)
    val claimed = bool("claimed").default(false)
}

object RatingPrizes : LongIdTable() {
    val userId = reference("user_id", Users)
    val locationId = reference("location_id", Locations)
    val prizeDate = date("prize_date")
    val rank = integer("rank")
    val coins = integer("coins")
    val claimed = bool("claimed").default(false)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object ReferralLinks : LongIdTable() {
    val userId = reference("user_id", Users)
    val token = varchar("token", 100).uniqueIndex()
    val createdAt = timestamp("created_at")
}

object ReferralRewards : LongIdTable() {
    val userId = reference("user_id", Users)
    val lureId = reference("lure_id", Lures).nullable()
    val packageId = varchar("package_id", 100).nullable()
    val qty = integer("qty").default(1)
    val claimed = bool("claimed").default(false)
}

object ShopDiscounts : LongIdTable() {
    val packageId = varchar("package_id", 100).uniqueIndex()
    val price = integer("price")
    val startDate = date("start_date")
    val endDate = date("end_date")
}

object Achievements : LongIdTable() {
    val code = varchar("code", 100).uniqueIndex()
    val nameRu = varchar("name_ru", 200)
    val nameEn = varchar("name_en", 200)
    val descRu = varchar("desc_ru", 300)
    val descEn = varchar("desc_en", 300)
}

object AchievementProgress : LongIdTable() {
    val userId = reference("user_id", Users)
    val achievementId = reference("achievement_id", Achievements)
    val level = integer("level").default(0)
    val claimedLevel = integer("claimed_level").default(0)
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }
}

object QuestProgress : LongIdTable() {
    val userId = reference("user_id", Users)
    val code = varchar("code", 100)
    val period = varchar("period", 20)
    val periodStart = date("period_start")
    val progress = integer("progress").default(0)
    val target = integer("target")
    val rewardCoins = integer("reward_coins")
    val completedAt = timestamp("completed_at").nullable()
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }

    init {
        uniqueIndex(userId, code, period, periodStart)
    }
}

object Clubs : LongIdTable() {
    val name = varchar("name", 50)
    val presidentId = reference("president_id", Users)
    val info = varchar("info", 500).default("")
    val minJoinWeightKg = double("min_join_weight_kg").default(0.0)
    val recruitingOpen = bool("recruiting_open").default(true)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object ClubMembers : LongIdTable() {
    val clubId = reference("club_id", Clubs)
    val userId = reference("user_id", Users).uniqueIndex()
    val role = varchar("role", 20)
    val joinedAt = timestamp("joined_at").clientDefault { Instant.now() }

    init {
        uniqueIndex(clubId, userId)
    }
}

object ClubQuestProgress : Table() {
    val clubId = reference("club_id", Clubs)
    val code = varchar("code", 100)
    val periodStart = date("period_start")
    val progress = integer("progress").default(0)
    val target = integer("target")
    val rewardCoins = integer("reward_coins")
    val completedAt = timestamp("completed_at").nullable()
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }

    override val primaryKey = PrimaryKey(clubId, code, periodStart)
}

object ClubQuestMemberProgress : Table() {
    val clubId = reference("club_id", Clubs)
    val code = varchar("code", 100)
    val periodStart = date("period_start")
    val userId = reference("user_id", Users)
    val progress = integer("progress").default(0)
    val updatedAt = timestamp("updated_at").clientDefault { Instant.now() }

    override val primaryKey = PrimaryKey(clubId, code, periodStart, userId)
}

object ClubQuestRewardRecipients : Table() {
    val clubId = reference("club_id", Clubs)
    val code = varchar("code", 100)
    val periodStart = date("period_start")
    val userId = reference("user_id", Users)
    val rewardCoins = integer("reward_coins")
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }

    override val primaryKey = PrimaryKey(clubId, code, periodStart, userId)
}

object ClubWeeklyContributions : Table() {
    val clubId = reference("club_id", Clubs)
    val userId = reference("user_id", Users)
    val weekStart = date("week_start")
    val coins = integer("coins").default(0)
    override val primaryKey = PrimaryKey(clubId, userId, weekStart)
}

object ClubWeeklySnapshots : Table() {
    val clubId = reference("club_id", Clubs)
    val userId = reference("user_id", Users)
    val weekStart = date("week_start")
    val name = varchar("name", 100).nullable()
    val role = varchar("role", 20)
    val coins = integer("coins").default(0)
    override val primaryKey = PrimaryKey(clubId, userId, weekStart)
}

object ClubWeeklyRewards : LongIdTable() {
    val clubId = reference("club_id", Clubs)
    val userId = reference("user_id", Users)
    val weekStart = date("week_start")
    val coins = integer("coins").default(0)
    val claimed = bool("claimed").default(false)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}

object ClubChatMessages : LongIdTable() {
    val clubId = reference("club_id", Clubs)
    val message = varchar("message", 500)
    val createdAt = timestamp("created_at").clientDefault { Instant.now() }
}
