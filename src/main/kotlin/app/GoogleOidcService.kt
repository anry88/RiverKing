package app

import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import db.AuthIdentities
import db.GoogleOidcStates
import db.Users
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import service.FishingService
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Official Google web OIDC (Authorization Code + PKCE S256 + nonce). The
 * verified Google `sub` is the identity; matching `provider="google"` Android
 * identities open the same profile. An email match alone never links profiles.
 */
class GoogleOidcService(
    private val env: Env,
    private val fishing: FishingService,
    private val clock: Clock = Clock.systemUTC(),
    private val backend: GoogleOidcBackend = KtorGoogleOidcBackend(env),
) {
    data class StartResult(val authorizationUrl: String, val bindingCookieValue: String, val expiresAt: Instant)

    data class CallbackResult(val userId: Long?, val error: String? = null)

    val enabled: Boolean
        get() = env.googleOidcEnabled && env.googleOidcClientId.isNotBlank() && env.googleOidcClientSecret.isNotBlank()

    fun start(refToken: String?, callbackUrl: String): StartResult {
        val state = randomToken()
        val binding = randomToken()
        val codeVerifier = randomToken()
        val codeChallenge = base64Url(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.UTF_8)))
        val nonce = randomToken()
        val now = clock.instant()
        val expiresAt = now.plus(STATE_TTL)
        transaction {
            GoogleOidcStates.insert {
                it[id] = state
                it[bindingHash] = hashToken(binding)
                it[GoogleOidcStates.codeVerifier] = codeVerifier
                it[GoogleOidcStates.nonce] = nonce
                it[GoogleOidcStates.refToken] = refToken?.take(128)
                it[createdAt] = now
                it[GoogleOidcStates.expiresAt] = expiresAt
                it[consumedAt] = null
            }
        }
        val params = listOf(
            "client_id" to env.googleOidcClientId,
            "redirect_uri" to callbackUrl,
            "response_type" to "code",
            "scope" to "openid email profile",
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "nonce" to nonce,
            "access_type" to "online",
            "prompt" to "select_account",
        )
        return StartResult("$AUTHORIZATION_ENDPOINT?" + params.formUrlEncode(), binding, expiresAt)
    }

    suspend fun handleCallback(
        state: String?,
        code: String?,
        errorParam: String?,
        bindingCookieValue: String?,
        callbackUrl: String,
    ): CallbackResult {
        if (errorParam != null) return CallbackResult(null, "provider_denied")
        if (state.isNullOrBlank() || code.isNullOrBlank()) return CallbackResult(null, "invalid_callback")
        if (bindingCookieValue.isNullOrBlank()) return CallbackResult(null, "invalid_binding")

        val record = transaction {
            val now = clock.instant()
            val row = GoogleOidcStates.select { GoogleOidcStates.id eq state }.singleOrNull() ?: return@transaction null
            if (row[GoogleOidcStates.consumedAt] != null) return@transaction null
            if (!row[GoogleOidcStates.expiresAt].isAfter(now)) return@transaction null
            if (!constantTimeEquals(row[GoogleOidcStates.bindingHash], hashToken(bindingCookieValue))) return@transaction null
            val updated = GoogleOidcStates.update({ (GoogleOidcStates.id eq state) and GoogleOidcStates.consumedAt.isNull() }) {
                it[consumedAt] = now
            }
            if (updated == 0) return@transaction null
            StateRecord(row[GoogleOidcStates.codeVerifier], row[GoogleOidcStates.nonce], row[GoogleOidcStates.refToken])
        } ?: return CallbackResult(null, "invalid_state")

        val idToken = try {
            backend.exchangeCode(code, callbackUrl, record.codeVerifier)
        } catch (e: Exception) { return CallbackResult(null, "token_exchange_failed") }
        val verified = try {
            backend.verifyIdToken(idToken, record.nonce, clock.instant())
        } catch (e: Exception) { return CallbackResult(null, "invalid_id_token") }
            ?: return CallbackResult(null, "invalid_id_token")

        val userId = transaction { resolveUser(verified, record.refToken) }
        return CallbackResult(userId)
    }

    private fun resolveUser(verified: GoogleOidcUser, refToken: String?): Long {
        val identity = AuthIdentities.select {
            (AuthIdentities.provider eq GOOGLE_PROVIDER) and (AuthIdentities.subject eq verified.subject)
        }.singleOrNull()
        if (identity != null) {
            val userId = identity[AuthIdentities.userId].value
            AuthIdentities.update({ AuthIdentities.id eq identity[AuthIdentities.id].value }) {
                it[AuthIdentities.email] = verified.email
                it[AuthIdentities.emailVerified] = verified.emailVerified
                it[AuthIdentities.lastLoginAt] = clock.instant()
            }
            return userId
        }
        // Email match alone does NOT link profiles.
        val createdUserId = fishing.createUser(language = null, refToken = refToken, registrationSource = "browser_google_oidc")
        AuthIdentities.insert {
            it[AuthIdentities.userId] = createdUserId
            it[AuthIdentities.provider] = GOOGLE_PROVIDER
            it[AuthIdentities.subject] = verified.subject
            it[AuthIdentities.email] = verified.email
            it[AuthIdentities.emailVerified] = verified.emailVerified
            it[AuthIdentities.createdAt] = clock.instant()
            it[AuthIdentities.lastLoginAt] = clock.instant()
        }
        return createdUserId
    }

    private data class StateRecord(val codeVerifier: String, val nonce: String, val refToken: String?)

    companion object {
        const val GOOGLE_PROVIDER = "google"
        const val BINDING_COOKIE = "rk_goidc_binding"
        const val CALLBACK_PATH = "/api/browser/auth/google-oidc/callback"
        const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        val STATE_TTL: Duration = Duration.ofMinutes(10)
        private val random = SecureRandom()
        fun randomToken(): String { val raw = ByteArray(32); random.nextBytes(raw); return base64Url(raw) }
        fun base64Url(raw: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        fun hashToken(token: String): String = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

interface GoogleOidcBackend {
    suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String
    suspend fun verifyIdToken(idToken: String, nonce: String, now: Instant): GoogleOidcUser?
}

data class GoogleOidcUser(val subject: String, val email: String?, val emailVerified: Boolean)

class KtorGoogleOidcBackend(
    private val env: Env,
    private val http: HttpClient = HttpClient(CIO),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : GoogleOidcBackend {
    private val verifier by lazy {
        GoogleIdTokenVerifier.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance())
            .setAudience(listOf(env.googleOidcClientId)).build()
    }

    override suspend fun exchangeCode(code: String, redirectUri: String, codeVerifier: String): String {
        val body = listOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to redirectUri,
            "client_id" to env.googleOidcClientId,
            "client_secret" to env.googleOidcClientSecret,
            "code_verifier" to codeVerifier,
        ).formUrlEncode()
        val response = http.post(TOKEN_ENDPOINT) {
            header(HttpHeaders.ContentType, ContentType.Application.FormUrlEncoded.toString())
            setBody(body)
        }.bodyAsText()
        return json.parseToJsonElement(response).jsonObject["id_token"]?.jsonPrimitive?.content
            ?: error("id_token missing in Google token response")
    }

    override suspend fun verifyIdToken(idToken: String, nonce: String, now: Instant): GoogleOidcUser? {
        val token = verifier.verify(idToken) ?: return null
        if (token.payload.nonce != nonce) return null
        val subject = token.payload.subject ?: return null
        return GoogleOidcUser(subject, token.payload.email, token.payload.emailVerified == true)
    }

    companion object { const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token" }
}
