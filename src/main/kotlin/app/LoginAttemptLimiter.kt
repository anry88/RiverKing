package app

import db.AuthLoginAttempts
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Server-side brute-force protection for credential login.
 *
 * Failures are stored in [AuthLoginAttempts] per scope (currently the
 * normalized account identifier) inside a rolling window. Only an unsalted
 * HMAC of the identifier is persisted, so the table cannot be used to
 * enumerate logins.
 *
 * The limiter is shared by every password entry point (Mini App, Android and
 * browser) so a profile cannot be attacked through a surface with weaker
 * throttling than the others.
 */
class LoginAttemptLimiter(
    private val maxAttempts: Int,
    windowMinutes: Long,
    secret: String,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val window: Duration = Duration.ofMinutes(windowMinutes.coerceAtLeast(1))
    private val secretKey = secret.toByteArray(StandardCharsets.UTF_8)

    data class Decision(val allowed: Boolean, val retryAfterSeconds: Long)

    fun check(scope: String, subject: String): Decision {
        val now = clock.instant()
        val threshold = now.minus(window)
        val key = hash(scope, subject)
        val oldest = transaction {
            AuthLoginAttempts
                .select {
                    (AuthLoginAttempts.scope eq scope) and
                        (AuthLoginAttempts.subjectHash eq key) and
                        (AuthLoginAttempts.attemptedAt greaterEq threshold)
                }
                .orderBy(AuthLoginAttempts.attemptedAt)
                .limit(maxAttempts)
                .map { it[AuthLoginAttempts.attemptedAt] }
        }
        if (oldest.size < maxAttempts) return Decision(allowed = true, retryAfterSeconds = 0)
        val retryAfter = Duration.between(now, oldest.first().plus(window)).seconds.coerceAtLeast(1)
        return Decision(allowed = false, retryAfterSeconds = retryAfter)
    }

    fun recordFailure(scope: String, subject: String) {
        val now = clock.instant()
        val key = hash(scope, subject)
        transaction {
            AuthLoginAttempts.deleteWhere { attemptedAt less now.minus(window) }
            AuthLoginAttempts.insert {
                it[AuthLoginAttempts.scope] = scope
                it[subjectHash] = key
                it[attemptedAt] = now
            }
        }
    }

    fun clear(scope: String, subject: String) {
        val key = hash(scope, subject)
        transaction {
            AuthLoginAttempts.deleteWhere {
                (AuthLoginAttempts.scope eq scope) and (AuthLoginAttempts.subjectHash eq key)
            }
        }
    }

    private fun hash(scope: String, subject: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey, "HmacSHA256"))
        return mac.doFinal("$scope:$subject".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
