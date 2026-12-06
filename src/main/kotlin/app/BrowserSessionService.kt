package app

import db.BrowserSessions
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Server-side browser sessions.
 *
 * The browser keeps only an opaque random secret in a host-only cookie. The
 * database stores its SHA-256 hash together with idle and absolute expiry
 * timestamps, so a stolen database cannot be replayed as a cookie and a
 * provider token is never part of the game session.
 *
 * These sessions are intentionally separate from [AppSession] (the Telegram
 * Mini App cookie) and from Android bearer/refresh tokens: nothing here issues
 * or accepts either of those credentials.
 */
class BrowserSessionService(
    env: Env,
    private val clock: Clock = Clock.systemUTC(),
) {
    data class Created(
        val cookieToken: String,
        val csrfToken: String,
        val userId: Long,
        val idleExpiresAt: Instant,
        val absoluteExpiresAt: Instant,
    )

    data class Resolved(
        val sessionId: String,
        val userId: Long,
        val csrfToken: String,
        val idleExpiresAt: Instant,
        val absoluteExpiresAt: Instant,
    )

    private val idleTtl: Duration = Duration.ofMinutes(env.browserSessionIdleTtlMinutes)
    private val absoluteTtl: Duration = Duration.ofDays(env.browserSessionAbsoluteTtlDays)
    private val sessionSecret = env.authTokenSecret.toByteArray(StandardCharsets.UTF_8)
    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    /** Create a fresh session for an authenticated user (login, registration, identity switch). */
    fun create(userId: Long, userAgent: String? = null): Created {
        val now = clock.instant()
        purgeStale(now)
        val token = randomToken()
        val id = hashToken(token)
        val idleExpiresAt = minOf(now.plus(idleTtl), now.plus(absoluteTtl))
        val absoluteExpiresAt = now.plus(absoluteTtl)
        transaction {
            BrowserSessions.insert {
                it[BrowserSessions.id] = id
                it[BrowserSessions.userId] = userId
                it[createdAt] = now
                it[lastSeenAt] = now
                it[BrowserSessions.idleExpiresAt] = idleExpiresAt
                it[BrowserSessions.absoluteExpiresAt] = absoluteExpiresAt
                it[BrowserSessions.userAgent] = userAgent?.take(255)
            }
        }
        return Created(
            cookieToken = token,
            csrfToken = csrfToken(id),
            userId = userId,
            idleExpiresAt = idleExpiresAt,
            absoluteExpiresAt = absoluteExpiresAt,
        )
    }

    /**
     * Rotate the current browser session: revoke the presented session and issue
     * a new cookie. Used on login and whenever the authenticated identity changes,
     * so the pre-login cookie can never be reused.
     */
    fun rotate(currentToken: String?, userId: Long, userAgent: String? = null): Created {
        val created = create(userId, userAgent)
        if (currentToken != null) {
            val previousId = hashToken(currentToken)
            transaction {
                BrowserSessions.update({
                    (BrowserSessions.id eq previousId) and
                        (BrowserSessions.userId eq userId) and
                        (BrowserSessions.revokedAt eq null)
                }) {
                    it[revokedAt] = clock.instant()
                    it[rotatedTo] = hashToken(created.cookieToken)
                }
            }
        }
        return created
    }

    /** Resolve a cookie token. Returns null for unknown, revoked or expired sessions. */
    fun resolve(cookieToken: String, touchIdle: Boolean = true): Resolved? {
        if (cookieToken.isBlank()) return null
        val id = hashToken(cookieToken)
        val now = clock.instant()
        return transaction {
            val row = BrowserSessions
                .select { BrowserSessions.id eq id }
                .singleOrNull() ?: return@transaction null
            if (row[BrowserSessions.revokedAt] != null) return@transaction null
            if (!row[BrowserSessions.absoluteExpiresAt].isAfter(now)) return@transaction null
            if (!row[BrowserSessions.idleExpiresAt].isAfter(now)) return@transaction null

            if (touchIdle && now.minusSeconds(SLIDING_TOUCH_SECONDS).isAfter(row[BrowserSessions.lastSeenAt])) {
                val extended = minOf(now.plus(idleTtl), row[BrowserSessions.absoluteExpiresAt])
                BrowserSessions.update({ BrowserSessions.id eq id }) {
                    it[lastSeenAt] = now
                    it[idleExpiresAt] = extended
                }
                Resolved(
                    sessionId = id,
                    userId = row[BrowserSessions.userId].value,
                    csrfToken = csrfToken(id),
                    idleExpiresAt = extended,
                    absoluteExpiresAt = row[BrowserSessions.absoluteExpiresAt],
                )
            } else {
                Resolved(
                    sessionId = id,
                    userId = row[BrowserSessions.userId].value,
                    csrfToken = csrfToken(id),
                    idleExpiresAt = row[BrowserSessions.idleExpiresAt],
                    absoluteExpiresAt = row[BrowserSessions.absoluteExpiresAt],
                )
            }
        }
    }

    /** Revoke the session behind the given cookie token (logout). */
    fun revoke(cookieToken: String) {
        if (cookieToken.isBlank()) return
        val id = hashToken(cookieToken)
        transaction {
            BrowserSessions.update({ BrowserSessions.id eq id }) {
                it[revokedAt] = clock.instant()
            }
        }
    }

    /** Revoke every browser session of a user (account deletion, forced sign-out). */
    fun revokeAllForUser(userId: Long) {
        val now = clock.instant()
        transaction {
            BrowserSessions.update({
                (BrowserSessions.userId eq userId) and
                    (BrowserSessions.revokedAt eq null)
            }) {
                it[revokedAt] = now
            }
        }
    }

    fun verifyCsrf(session: Resolved, candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            session.csrfToken.toByteArray(StandardCharsets.UTF_8),
            candidate.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun csrfToken(sessionIdHash: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionSecret, "HmacSHA256"))
        return base64.encodeToString(
            mac.doFinal("browser-csrf:$sessionIdHash".toByteArray(StandardCharsets.UTF_8)),
        )
    }

    private fun hashToken(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun randomToken(): String {
        val raw = ByteArray(32)
        random.nextBytes(raw)
        return base64.encodeToString(raw)
    }

    /**
     * Bound the table: drop sessions that expired or were revoked more than a
     * week ago. Only runs on session creation, so it never slows down requests.
     */
    private fun purgeStale(now: Instant) {
        val cutoff = now.minus(Duration.ofDays(7))
        transaction {
            BrowserSessions.deleteWhere {
                (idleExpiresAt less cutoff) or (revokedAt less cutoff)
            }
        }
    }

    private companion object {
        const val SLIDING_TOUCH_SECONDS = 60L
    }
}
