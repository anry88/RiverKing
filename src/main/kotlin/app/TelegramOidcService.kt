package app

import db.AuthIdentities
import db.TelegramOidcStates
import db.Users
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import service.FishingService
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Official Telegram Login OIDC (Authorization Code + PKCE S256) for the
 * ordinary website. The verified Telegram ID is mapped to an existing RiverKing
 * profile with the same uniqueness rules as the bot-driven link flow; two game
 * profiles are never silently merged.
 */
class TelegramOidcService(
    private val env: Env,
    private val fishing: FishingService,
    private val clock: Clock = Clock.systemUTC(),
    private val backend: TelegramOidcBackend = KtorTelegramOidcBackend(env),
) {
    enum class Kind { LOGIN, LINK }

    data class StartResult(
        val authorizationUrl: String,
        val bindingCookieValue: String,
        val expiresAt: Instant,
    )

    data class CallbackResult(
        val kind: Kind,
        val userId: Long?,
        val error: String? = null,
        /** When set, the Telegram ID is already bound to another profile. */
        val conflictUserId: Long? = null,
    )

    val enabled: Boolean
        get() = env.telegramOidcEnabled &&
            env.telegramOidcClientId.isNotBlank() &&
            env.telegramOidcClientSecret.isNotBlank()

    fun start(kind: Kind, requesterUserId: Long?, refToken: String?, callbackUrl: String): StartResult {
        val state = randomToken()
        val binding = randomToken()
        val codeVerifier = randomToken()
        val codeChallenge = base64Url(
            MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.UTF_8)),
        )
        val nonce = randomToken()
        val now = clock.instant()
        val expiresAt = now.plus(STATE_TTL)
        transaction {
            TelegramOidcStates.insert {
                it[id] = state
                it[TelegramOidcStates.kind] = kind.name
                it[TelegramOidcStates.requesterUserId] = requesterUserId
                it[bindingHash] = hashToken(binding)
                it[TelegramOidcStates.codeVerifier] = codeVerifier
                it[TelegramOidcStates.nonce] = nonce
                it[TelegramOidcStates.refToken] = refToken?.take(128)
                it[createdAt] = now
                it[TelegramOidcStates.expiresAt] = expiresAt
                it[consumedAt] = null
            }
        }
        val params = listOf(
            "client_id" to env.telegramOidcClientId,
            "redirect_uri" to callbackUrl,
            "response_type" to "code",
            "scope" to "openid profile",
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "nonce" to nonce,
        )
        val authorizationUrl = "$AUTHORIZATION_ENDPOINT?" + params.formUrlEncode()
        return StartResult(authorizationUrl, binding, expiresAt)
    }

    suspend fun handleCallback(
        state: String?,
        code: String?,
        errorParam: String?,
        bindingCookieValue: String?,
        callbackUrl: String,
        currentBrowserUserId: Long?,
    ): CallbackResult {
        if (errorParam != null) return CallbackResult(kind = Kind.LOGIN, userId = null, error = "provider_denied")
        if (state.isNullOrBlank() || code.isNullOrBlank()) {
            return CallbackResult(kind = Kind.LOGIN, userId = null, error = "invalid_callback")
        }
        if (bindingCookieValue.isNullOrBlank()) {
            return CallbackResult(kind = Kind.LOGIN, userId = null, error = "invalid_binding")
        }

        val record = transaction {
            val now = clock.instant()
            val row = TelegramOidcStates.select { TelegramOidcStates.id eq state }.singleOrNull()
                ?: return@transaction null
            if (row[TelegramOidcStates.consumedAt] != null) return@transaction null
            if (!row[TelegramOidcStates.expiresAt].isAfter(now)) return@transaction null
            if (!constantTimeEquals(row[TelegramOidcStates.bindingHash], hashToken(bindingCookieValue))) return@transaction null
            // One-time: consume atomically; a replay finds nothing.
            val updated = TelegramOidcStates.update({
                (TelegramOidcStates.id eq state) and TelegramOidcStates.consumedAt.isNull()
            }) { it[consumedAt] = now }
            if (updated == 0) return@transaction null
            StateRecord(
                kind = Kind.valueOf(row[TelegramOidcStates.kind]),
                requesterUserId = row[TelegramOidcStates.requesterUserId]?.value,
                codeVerifier = row[TelegramOidcStates.codeVerifier],
                refToken = row[TelegramOidcStates.refToken],
            )
        } ?: return CallbackResult(kind = Kind.LOGIN, userId = null, error = "invalid_state")

        val kind = record.kind
        if (kind == Kind.LINK) {
            val requester = record.requesterUserId
                ?: return CallbackResult(kind = kind, userId = null, error = "invalid_state")
            // The callback must finish in the same browser session that started linking.
            if (currentBrowserUserId != requester) {
                return CallbackResult(kind = kind, userId = null, error = "invalid_binding")
            }
        }

        val idToken = try {
            backend.exchangeCode(code, callbackUrl, record.codeVerifier)
        } catch (e: Exception) {
            return CallbackResult(kind = kind, userId = null, error = "token_exchange_failed")
        }
        val telegram = try {
            backend.verifyIdToken(idToken, clock.instant())
        } catch (e: Exception) {
            return CallbackResult(kind = kind, userId = null, error = "invalid_id_token")
        } ?: return CallbackResult(kind = kind, userId = null, error = "invalid_id_token")

        return when (kind) {
            Kind.LOGIN -> resolveLogin(telegram, record.refToken)
            Kind.LINK -> linkTelegram(record.requesterUserId!!, telegram)
        }
    }

    private fun resolveLogin(telegram: TelegramOidcUser, refToken: String?): CallbackResult {
        val existing = findUserByTelegramId(telegram.id)
        val userId = existing ?: fishing.ensureUserByTgId(
            tgId = telegram.id,
            firstName = telegram.firstName,
            lastName = telegram.lastName,
            username = telegram.username,
            refToken = refToken,
            registrationSource = "browser_telegram",
        )
        return CallbackResult(kind = Kind.LOGIN, userId = userId)
    }

    private fun linkTelegram(targetUserId: Long, telegram: TelegramOidcUser): CallbackResult = transaction {
        val userRow = Users.select { Users.id eq targetUserId }.singleOrNull()
            ?: return@transaction CallbackResult(kind = Kind.LINK, userId = null, error = "invalid_state")

        val existingLinkedUserId = findUserByTelegramId(telegram.id)
        if (existingLinkedUserId != null && existingLinkedUserId != targetUserId) {
            return@transaction CallbackResult(
                kind = Kind.LINK,
                userId = null,
                error = "telegram_already_bound",
                conflictUserId = existingLinkedUserId,
            )
        }

        val existingIdentity = AuthIdentities.select {
            (AuthIdentities.userId eq targetUserId) and (AuthIdentities.provider eq TELEGRAM_PROVIDER)
        }.singleOrNull()
        val existingSubject = existingIdentity?.get(AuthIdentities.subject)
        if (existingSubject != null && existingSubject != telegram.id.toString()) {
            return@transaction CallbackResult(kind = Kind.LINK, userId = null, error = "user_already_linked_to_other_telegram")
        }
        val currentTgId = userRow[Users.tgId]
        if (currentTgId != null && currentTgId != telegram.id) {
            return@transaction CallbackResult(kind = Kind.LINK, userId = null, error = "user_already_linked_to_other_telegram")
        }

        val now = clock.instant()
        Users.update({ Users.id eq targetUserId }) {
            it[Users.tgId] = telegram.id
            if (telegram.firstName != null) it[Users.firstName] = telegram.firstName
            if (telegram.lastName != null) it[Users.lastName] = telegram.lastName
            if (telegram.username != null) it[Users.username] = telegram.username
            it[Users.lastSeenAt] = now
        }
        if (existingIdentity == null) {
            AuthIdentities.insert {
                it[AuthIdentities.userId] = targetUserId
                it[AuthIdentities.provider] = TELEGRAM_PROVIDER
                it[AuthIdentities.subject] = telegram.id.toString()
                it[AuthIdentities.email] = null
                it[AuthIdentities.emailVerified] = false
                it[AuthIdentities.createdAt] = now
                it[AuthIdentities.lastLoginAt] = now
            }
        } else {
            AuthIdentities.update({ AuthIdentities.id eq existingIdentity[AuthIdentities.id].value }) {
                it[AuthIdentities.lastLoginAt] = now
            }
        }
        CallbackResult(kind = Kind.LINK, userId = targetUserId)
    }

    private fun findUserByTelegramId(telegramId: Long): Long? = transaction {
        val subject = telegramId.toString()
        val userFromUsers = Users.select { Users.tgId eq telegramId }.singleOrNull()?.get(Users.id)?.value
        if (userFromUsers != null) return@transaction userFromUsers
        AuthIdentities.select {
            (AuthIdentities.provider eq TELEGRAM_PROVIDER) and (AuthIdentities.subject eq subject)
        }.singleOrNull()?.get(AuthIdentities.userId)?.value
    }

    private data class StateRecord(
        val kind: Kind,
        val requesterUserId: Long?,
        val codeVerifier: String,
        val refToken: String?,
    )

    companion object {
        const val TELEGRAM_PROVIDER = "telegram"
        const val BINDING_COOKIE = "rk_oidc_binding"
        const val CALLBACK_PATH = "/api/browser/auth/telegram/callback"
        const val AUTHORIZATION_ENDPOINT = "https://oauth.telegram.org/auth"
        val STATE_TTL: Duration = Duration.ofMinutes(10)
        private val random = SecureRandom()

        fun randomToken(): String {
            val raw = ByteArray(32)
            random.nextBytes(raw)
            return base64Url(raw)
        }

        fun base64Url(raw: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

        fun hashToken(token: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(token.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

/** Separated so tests can inject a fake provider; the real impl talks to Telegram. */
interface TelegramOidcBackend {
    suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String
    suspend fun verifyIdToken(idToken: String, now: Instant): TelegramOidcUser?
}

data class TelegramOidcUser(
    val id: Long,
    val firstName: String?,
    val lastName: String?,
    val username: String?,
)

/** Real Telegram OIDC backend: token exchange + RS256 ID-token verification against Telegram JWKS. */
class KtorTelegramOidcBackend(
    private val env: Env,
    private val http: HttpClient = HttpClient(CIO),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : TelegramOidcBackend {
    override suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String {
        val basic = Base64.getEncoder().encodeToString(
            "${env.telegramOidcClientId}:${env.telegramOidcClientSecret}".toByteArray(Charsets.UTF_8),
        )
        val body = listOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to redirectUri,
            "client_id" to env.telegramOidcClientId,
            "code_verifier" to codeVerifier,
        ).formUrlEncode()
        val response = http.post(TOKEN_ENDPOINT) {
            header(HttpHeaders.Authorization, "Basic $basic")
            header(HttpHeaders.ContentType, ContentType.Application.FormUrlEncoded.toString())
            setBody(body)
        }.bodyAsText()
        return json.parseToJsonElement(response).jsonObject["id_token"]?.jsonPrimitive?.content
            ?: error("id_token missing in Telegram token response")
    }

    override suspend fun verifyIdToken(idToken: String, now: Instant): TelegramOidcUser? {
        val parts = idToken.split('.')
        if (parts.size != 3) return null
        val header = json.parseToJsonElement(base64UrlDecode(parts[0]).toString(Charsets.UTF_8)).jsonObject
        val kid = header["kid"]?.jsonPrimitive?.content
        if (header["alg"]?.jsonPrimitive?.content != "RS256") return null
        val payload = json.parseToJsonElement(base64UrlDecode(parts[1]).toString(Charsets.UTF_8)).jsonObject

        if (payload["iss"]?.jsonPrimitive?.content != ISSUER) return null
        if (payload["aud"]?.jsonPrimitive?.content != env.telegramOidcClientId) return null
        val exp = payload["exp"]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
        if (!now.isBefore(Instant.ofEpochSecond(exp + CLOCK_SKEW_SECONDS))) return null
        val sub = payload["sub"]?.jsonPrimitive?.content ?: return null
        val telegramId = sub.toLongOrNull()
            ?: payload["id"]?.jsonPrimitive?.content?.toLongOrNull()
            ?: return null

        val keys = fetchJwks()
        val jwk = keys.firstOrNull { it.kid == kid } ?: keys.firstOrNull() ?: return null
        val publicKey = jwk.rsaPublicKey() ?: return null
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(publicKey)
        signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.UTF_8))
        if (!signature.verify(base64UrlDecode(parts[2]))) return null

        return TelegramOidcUser(
            id = telegramId,
            firstName = payload["given_name"]?.jsonPrimitive?.content ?: payload["name"]?.jsonPrimitive?.content,
            lastName = payload["family_name"]?.jsonPrimitive?.content,
            username = payload["preferred_username"]?.jsonPrimitive?.content,
        )
    }

    private suspend fun fetchJwks(): List<Jwk> {
        val text = http.get(JWKS_ENDPOINT).bodyAsText()
        val body = json.parseToJsonElement(text).jsonObject
        val keys = body["keys"]?.jsonArray ?: return emptyList()
        return keys.mapNotNull { key ->
            val obj = key.jsonObject
            Jwk(
                kid = obj["kid"]?.jsonPrimitive?.content,
                kty = obj["kty"]?.jsonPrimitive?.content,
                n = obj["n"]?.jsonPrimitive?.content,
                e = obj["e"]?.jsonPrimitive?.content,
            )
        }.filter { it.kty == "RSA" }
    }

    private data class Jwk(val kid: String?, val kty: String?, val n: String?, val e: String?) {
        fun rsaPublicKey(): RSAPublicKey? {
            val modulus = n?.let { base64UrlDecode(it) } ?: return null
            val exponent = e?.let { base64UrlDecode(it) } ?: return null
            return KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(BigInteger(1, modulus), BigInteger(1, exponent)),
            ) as RSAPublicKey
        }
    }

    companion object {
        const val ISSUER = "https://oauth.telegram.org"
        const val TOKEN_ENDPOINT = "https://oauth.telegram.org/token"
        const val JWKS_ENDPOINT = "https://oauth.telegram.org/.well-known/jwks.json"
        const val CLOCK_SKEW_SECONDS = 60L
    }
}

private fun base64UrlDecode(value: String): ByteArray =
    Base64.getUrlDecoder().decode(value.padEnd((value.length + 3) / 4 * 4, '='))
