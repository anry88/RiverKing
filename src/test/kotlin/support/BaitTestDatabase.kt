package support

import app.Env
import db.DB
import org.junit.rules.ExternalResource
import java.sql.DriverManager
import java.util.UUID

/** Isolate each bait test on the disposable local PostgreSQL instance when configured. */
class BaitTestDatabase : ExternalResource() {
    private var cleanup: (() -> Unit)? = null

    fun configure(base: Env): Env {
        val port = System.getenv("RIV31_TEST_PG_PORT")?.toInt() ?: return base
        val password = requireNotNull(System.getenv("RIV31_TEST_PG_PASSWORD"))
        val url = "jdbc:postgresql://127.0.0.1:$port/riv31_test"
        val schema = "bait_" + UUID.randomUUID().toString().replace("-", "")
        fun execute(sql: String) {
            DriverManager.getConnection(url, "postgres", password).use { connection ->
                connection.createStatement().use { it.execute(sql) }
            }
        }
        check(cleanup == null)
        execute("CREATE SCHEMA $schema")
        cleanup = { execute("DROP SCHEMA $schema CASCADE") }
        return base.copy(dbUrl = "$url?currentSchema=$schema", dbUser = "postgres", dbPass = password, dbMaxPoolSize = 6)
    }

    override fun after() {
        cleanup?.let {
            DB.close()
            it()
        }
    }
}
