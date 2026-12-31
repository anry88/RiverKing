package db

import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import service.BaitResolver
import java.security.MessageDigest
import java.sql.Connection
import java.util.HexFormat

/**
 * Offline only. Run on an isolated PostgreSQL restore while writers are stopped.
 * Never called by DB.init or by a game request. See docs/bait-crafting/cutover.md.
 */
internal object BaitCutover {
    data class Audit(val digest: String, val accounts: Long, val units: Long, val types: Map<String, Long>)
    data class Report(val before: Audit, val after: Audit, val stacks: Int, val selected: Int, val referrals: Int)

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2 && args[0] == "--dry-run" ||
            args.size == 3 && args[0] == "--apply" && args[2].matches(Regex("[0-9a-f]{64}"))) {
            "Usage: db.BaitCutover --dry-run database | --apply database reviewed-sha256"
        }
        val url = requireNotNull(System.getenv("RIV39_JDBC"))
        require(url.startsWith("jdbc:postgresql:"))
        val db = Database.connect(url, driver = "org.postgresql.Driver",
            user = requireNotNull(System.getenv("RIV39_USER")), password = requireNotNull(System.getenv("RIV39_PASSWORD")))
        val report = run(db, args[1], args.getOrNull(2))
        println("mode=${args[0]} accounts=${report.before.accounts} units=${report.before.units} " +
            "stacks=${report.stacks} selected=${report.selected} referrals=${report.referrals}")
        println("types=${report.after.types}")
        println("before=${report.before.digest} after=${report.after.digest}")
    }

    fun run(db: Database, databaseName: String, reviewed: String? = null): Report = transaction(db) {
        maxAttempts = 1
        val sql = connection.connection as Connection
        check(sql.metaData.databaseProductName == "PostgreSQL" && sql.catalog == databaseName) { "Wrong database" }
        sql.createStatement().use { stmt ->
            stmt.execute("SET LOCAL lock_timeout = '5s'")
            stmt.execute("SET LOCAL TIME ZONE 'UTC'")
            stmt.execute("LOCK TABLE users, inventorylures, lures, referralrewards, pendingcatches, " +
                "durable_fishing_casts, catches, payments, userprizes, specialeventprizes, ratingprizes, " +
                "tournaments, specialevents, shopdiscounts IN SHARE ROW EXCLUSIVE MODE NOWAIT")
            fun empty(query: String) = stmt.executeQuery(query).use { !it.next() }
            check(empty("SELECT 1 FROM users WHERE is_casting OR cast_lure_id IS NOT NULL OR active_fishing_cast_id IS NOT NULL LIMIT 1") &&
                empty("SELECT 1 FROM pendingcatches LIMIT 1") &&
                empty("SELECT 1 FROM durable_fishing_casts WHERE final_json IS NULL LIMIT 1")) {
                "Unfinished casts. Drain on the originating version before taking the snapshot"
            }

            // Only the catalog schema and seed are needed. Never run startup recovery, rewards or other backfills.
            stmt.execute("ALTER TABLE lures ADD COLUMN IF NOT EXISTS code varchar(64)")
            stmt.execute("ALTER TABLE lures ADD COLUMN IF NOT EXISTS kind varchar(16) NOT NULL DEFAULT 'legacy'")
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS lures_catalog_code ON lures(code)")
            DB.seedFishingCatalog(missingOnly = true)
            BaitCatalog.install(atomic = true)
            stmt.execute("LOCK TABLE bait_active_casts, keepnet_inventory, keepnet_catch_credits, bait_craft_log, " +
                "bait_profiles IN SHARE ROW EXCLUSIVE MODE NOWAIT")
            check(empty("SELECT 1 FROM bait_active_casts LIMIT 1")) { "Active bait plans must finish first" }
            check(empty("SELECT 1 FROM keepnet_inventory WHERE units <> 0 LIMIT 1") &&
                empty("SELECT 1 FROM keepnet_catch_credits LIMIT 1") && empty("SELECT 1 FROM bait_craft_log LIMIT 1")) {
                "New game operations already exist. Do not run a pre-launch cutover"
            }
            stmt.execute("CREATE TEMP TABLE bait_map(old_id bigint PRIMARY KEY, new_id bigint UNIQUE NOT NULL) ON COMMIT DROP")
            sql.prepareStatement("""
                INSERT INTO bait_map
                SELECT old.id, target.id FROM lures old CROSS JOIN lures target
                JOIN bait_profiles p ON p.lure_id = target.id AND p.rules_version = ?
                WHERE old.name = ? AND old.kind = 'legacy' AND old.code IS NULL
                    AND target.code = ? AND target.kind = ? AND p.rarities = ?
            """.trimIndent()).use { insert ->
                val legacy = BaitResolver.legacy
                check(legacy.size == 8 && legacy.keys.count { it.endsWith("+") } == 4)
                for ((name, code) in legacy) {
                    val target = BaitCatalog.seed.baits.single { it.code == code }
                    val plus = name.endsWith("+")
                    check(!plus || target.allowed.containsAll(listOf("epic", "mythic", "legendary")))
                    insert.setInt(1, BaitCatalog.VERSION)
                    insert.setString(2, name)
                    insert.setString(3, code)
                    insert.setString(4, if (plus) "crafted" else "basic")
                    insert.setString(5, target.allowed.joinToString(","))
                    check(insert.executeUpdate() == 1) { "Missing or ambiguous mapping for $name" }
                }
            }
            check(empty("""SELECT 1 FROM lures l LEFT JOIN bait_map m ON l.id = m.old_id
                LEFT JOIN bait_profiles p ON p.lure_id = l.id AND p.rules_version = ${BaitCatalog.VERSION}
                WHERE m.old_id IS NULL AND (p.lure_id IS NULL OR l.code IS NULL OR l.kind NOT IN ('basic','crafted')) LIMIT 1""")) {
                "Unknown lure. Resolve before cutover"
            }
            check(empty("SELECT 1 FROM inventorylures WHERE qty < 0 LIMIT 1")) { "Negative inventory" }
            check(empty("""SELECT 1 FROM inventorylures i LEFT JOIN bait_map m ON i.lure_id = m.old_id
                GROUP BY i.user_id, coalesce(m.new_id, i.lure_id) HAVING sum(i.qty) > 2147483647 LIMIT 1""")) {
                "Merged stock would exceed Int.MAX_VALUE"
            }
            val before = audit(sql)
            check(reviewed == null || before.digest == reviewed) { "Source differs from the reviewed snapshot" }
            val stacks = stmt.executeUpdate("""
                INSERT INTO inventorylures(user_id, lure_id, qty)
                SELECT i.user_id, m.new_id, i.qty FROM inventorylures i JOIN bait_map m ON i.lure_id = m.old_id
                ON CONFLICT (user_id, lure_id) DO UPDATE SET qty = inventorylures.qty + excluded.qty
            """.trimIndent())
            val selected = stmt.executeUpdate("UPDATE users u SET current_lure_id = m.new_id FROM bait_map m WHERE u.current_lure_id = m.old_id")
            val referrals = stmt.executeUpdate("""UPDATE referralrewards r SET lure_id = m.new_id FROM bait_map m
                WHERE r.lure_id = m.old_id AND NOT r.claimed""")
            check(stmt.executeUpdate("DELETE FROM inventorylures i USING bait_map m WHERE i.lure_id = m.old_id") == stacks)
            check(empty("SELECT 1 FROM inventorylures i JOIN bait_map m ON i.lure_id = m.old_id") &&
                empty("SELECT 1 FROM users u JOIN bait_map m ON u.current_lure_id = m.old_id") &&
                empty("SELECT 1 FROM referralrewards r JOIN bait_map m ON r.lure_id = m.old_id WHERE NOT r.claimed"))
            val after = audit(sql)
            check(before == after) { "Account, inventory, history or reward checksum mismatch" }
            if (reviewed == null) rollback()
            Report(before, after, stacks, selected, referrals)
        }
    }

    // Stable codes, not sequence values. Ordered account/type totals catch even a swap between two wallets.
    // Stream to avoid materializing the catch history or writing personal data into the report.
    private fun audit(sql: Connection): Audit {
        val hash = MessageDigest.getInstance("SHA-256")
        fun add(value: String) {
            hash.update(value.toByteArray(Charsets.UTF_8))
            hash.update(0.toByte())
        }
        val totals = sortedMapOf<String, Long>()
        var accounts = 0L
        var units = 0L
        sql.createStatement().use { stmt ->
            stmt.fetchSize = 2048
            fun rows(name: String, query: String, visit: (java.sql.ResultSet) -> Unit = {}) {
                add(name)
                stmt.executeQuery(query).use { rs ->
                    while (rs.next()) {
                        add(rs.getString(1))
                        visit(rs)
                    }
                }
            }
            rows("catalog", "SELECT digest FROM bait_rule_versions ORDER BY rules_version")
            rows("users", """SELECT jsonb_build_array(to_jsonb(u) - 'current_lure_id', l.code)::text
                FROM users u LEFT JOIN bait_map m ON m.old_id = u.current_lure_id
                LEFT JOIN lures l ON l.id = coalesce(m.new_id, u.current_lure_id) ORDER BY u.id""") { accounts++ }
            rows("stock", """SELECT jsonb_build_array(i.user_id, l.code, sum(i.qty))::text, l.code, sum(i.qty)
                FROM inventorylures i LEFT JOIN bait_map m ON i.lure_id = m.old_id
                JOIN lures l ON l.id = coalesce(m.new_id, i.lure_id)
                GROUP BY i.user_id, l.code ORDER BY i.user_id, l.code COLLATE "C" """) {
                val qty = it.getLong(3)
                units = Math.addExact(units, qty)
                val code = it.getString(2)
                totals[code] = Math.addExact(totals[code] ?: 0L, qty)
            }
            rows("referrals", """SELECT CASE WHEN r.claimed THEN to_jsonb(r)
                ELSE jsonb_build_array(to_jsonb(r) - 'lure_id', l.code) END::text
                FROM referralrewards r LEFT JOIN bait_map m ON m.old_id = r.lure_id
                LEFT JOIN lures l ON l.id = coalesce(m.new_id, r.lure_id) ORDER BY r.id""")
            for (table in listOf("catches", "payments", "userprizes", "ratingprizes", "specialeventprizes",
                "tournaments", "specialevents", "shopdiscounts")) {
                rows(table, "SELECT to_jsonb(t)::text FROM $table t ORDER BY t.id")
            }
            rows("receipts", "SELECT to_jsonb(t)::text FROM durable_fishing_casts t ORDER BY t.cast_id")
        }
        return Audit(HexFormat.of().formatHex(hash.digest()), accounts, units, totals)
    }
}
