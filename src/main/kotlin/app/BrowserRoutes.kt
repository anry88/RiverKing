package app

import db.DbExecution
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.header
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import kotlinx.serialization.Serializable
import service.AndroidUpdateService
import service.FishingService
import java.net.URI
import java.time.Instant

/** Header that must echo the per-session CSRF token on state-changing browser calls. */
const val BROWSER_CSRF_HEADER = "X-CSRF-Token"

/**
 * Header the website sends on every API call. It lets the backend pick the
 * browser session over a Mini App session cookie that happens to share the same
 * cookie jar (for example Telegram Web on desktop), so two profiles never leak
 * into each other.
 */
const val BROWSER_CLIENT_HEADER = "X-RiverKing-Client"
const val BROWSER_CLIENT_VALUE = "browser"

/** Browser sessions are resolved once per request and stored here. */
val BrowserSessionAttributeKey = AttributeKey<BrowserSessionService.Resolved>("BrowserSession")

private val browserMutationMethods = setOf(HttpMethod.Post, HttpMethod.Put, HttpMethod.Patch, HttpMethod.Delete)

@Serializable
data class BrowserSessionUserDTO(
    val id: Long,
    val username: String? = null,
    val needsNickname: Boolean = false,
    val language: String = "en",
)

@Serializable
data class BrowserSessionDTO(
    val authenticated: Boolean,
    val browser: Boolean = true,
    val user: BrowserSessionUserDTO? = null,
    val csrfToken: String? = null,
    /** Sliding idle deadline; a new request extends it up to [expiresAt]. */
    val idleExpiresAt: Long? = null,
    /** Absolute session deadline after which a new login is required. */
    val expiresAt: Long? = null,
)

@Serializable
data class BrowserPasswordRegisterReq(
    val login: String,
    val password: String,
    val language: String? = null,
    val ref: String? = null,
)

@Serializable
data class BrowserPasswordLoginReq(val login: String, val password: String)

@Serializable
data class BrowserGoogleAuthReq(val idToken: String, val ref: String? = null)

@Serializable
data class TooManyAttemptsError(val error: String, val retryAfterSeconds: Long)

fun ApplicationCall.browserCookieToken(env: Env): String? =
    request.cookies[env.browserSessionCookieName]?.trim()?.takeIf { it.isNotEmpty() }

fun ApplicationCall.isBrowserMutation(): Boolean = request.httpMethod in browserMutationMethods

/** Host-only session cookie: no Domain attribute, HttpOnly, SameSite=Lax and Secure on HTTPS. */
fun browserSessionCookie(env: Env, token: String, maxAgeSeconds: Long): Cookie =
    Cookie(
        name = env.browserSessionCookieName,
        value = token,
        maxAge = maxAgeSeconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
        path = "/",
        secure = env.publicBaseUrl.startsWith("https", ignoreCase = true),
        httpOnly = true,
        extensions = mapOf("SameSite" to "Lax"),
    )

fun clearedBrowserSessionCookie(env: Env): Cookie =
    browserSessionCookie(env, "", 0).copy(expires = io.ktor.util.date.GMTDate.START)

/** Store a freshly issued browser session cookie on the response. */
fun ApplicationCall.setBrowserSessionCookie(env: Env, created: BrowserSessionService.Created) {
    val maxAge = created.absoluteExpiresAt.epochSecond - Instant.now().epochSecond
    response.cookies.append(browserSessionCookie(env, created.cookieToken, maxAge.coerceAtLeast(0)))
}

fun ApplicationCall.clearBrowserSessionCookie(env: Env) {
    response.cookies.append(clearedBrowserSessionCookie(env))
}

/**
 * Origin allow-list for state-changing browser requests. Only the game's own
 * public origin plus explicitly configured extra origins (BROWSER_ALLOWED_ORIGINS)
 * are accepted; `Origin: null`, missing origins and foreign sites are rejected.
 */
fun ApplicationCall.hasAllowedBrowserOrigin(env: Env): Boolean {
    val origin = normalizeOrigin(request.headers[HttpHeaders.Origin] ?: return false) ?: return false
    val allowed = buildSet {
        normalizeOrigin(env.publicBaseUrl)?.let(::add)
        env.browserAllowedOrigins.mapNotNullTo(this, ::normalizeOrigin)
    }
    return allowed.any { it.equals(origin, ignoreCase = true) }
}

internal fun normalizeOrigin(url: String): String? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase() ?: return null
    val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
    val port = if (uri.port > 0 && !defaultPort) ":${uri.port}" else ""
    return "$scheme://$host$port"
}

/**
 * Resolve the browser session for a request without touching the user row.
 * Browser credentials are ignored on requests that explicitly identify as
 * Android (platform header) or present an Authorization bearer token, so a
 * browser cookie can never be replayed as an Android/Mini App credential.
 */
suspend fun ApplicationCall.resolveBrowserSession(
    env: Env,
    sessions: BrowserSessionService,
    touchIdle: Boolean = true,
): BrowserSessionService.Resolved? {
    attributes.getOrNull(BrowserSessionAttributeKey)?.let { return it }
    if (request.headers[AndroidUpdateService.HEADER_PLATFORM]
            ?.equals(AndroidUpdateService.PLATFORM_ANDROID, ignoreCase = true) == true
    ) {
        return null
    }
    if (request.headers[HttpHeaders.Authorization]?.startsWith("Bearer ", ignoreCase = true) == true) return null
    val token = browserCookieToken(env) ?: return null
    val resolved = DbExecution.blocking { sessions.resolve(token, touchIdle) } ?: return null
    attributes.put(BrowserSessionAttributeKey, resolved)
    return resolved
}

/**
 * Validate a state-changing browser request (Origin + CSRF). Responds with a
 * 403/401 and returns null when the request must not proceed.
 */
suspend fun ApplicationCall.guardBrowserMutation(
    env: Env,
    sessions: BrowserSessionService,
): BrowserSessionService.Resolved? {
    if (!hasAllowedBrowserOrigin(env)) {
        respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
        return null
    }
    val resolved = resolveBrowserSession(env, sessions, touchIdle = false)
    if (resolved == null) {
        respond(HttpStatusCode.Unauthorized, mapOf("error" to "browser_session_required"))
        return null
    }
    val candidate = request.headers[BROWSER_CSRF_HEADER]
    if (!sessions.verifyCsrf(resolved, candidate)) {
        respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_csrf_rejected"))
        return null
    }
    return resolved
}

/**
 * Central guard for all browser-authenticated state-changing API calls. It is
 * installed in the request pipeline so individual game routes cannot forget it.
 */
fun Application.installBrowserMutationGuard(env: Env, sessions: BrowserSessionService) {
    intercept(ApplicationCallPipeline.Plugins) {
        if (!call.isBrowserMutation()) return@intercept
        if (!call.request.path().startsWith("/api/")) return@intercept
        // Other client surfaces authenticate explicitly; never let a browser
        // cookie influence Android or bearer-token calls.
        if (call.request.headers[AndroidUpdateService.HEADER_PLATFORM] != null) return@intercept
        if (call.request.headers[HttpHeaders.Authorization] != null) return@intercept
        // Sign-in/sign-up endpoints verify their own proof (initData signature,
        // password, provider token) before any session exists to protect.
        if (call.request.path().startsWith("/api/auth/")) return@intercept
        if (call.request.path().startsWith("/api/browser/auth/")) return@intercept
        if (call.browserCookieToken(env) == null) return@intercept
        if (call.resolveBrowserSession(env, sessions, touchIdle = false) == null) {
            // Expired/revoked cookie: reject instead of silently downgrading.
            call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "browser_session_required"))
            finish()
            return@intercept
        }
        if (!call.hasAllowedBrowserOrigin(env)) {
            call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            finish()
            return@intercept
        }
        val resolved = call.attributes.getOrNull(BrowserSessionAttributeKey)
        if (resolved == null || !sessions.verifyCsrf(resolved, call.request.headers[BROWSER_CSRF_HEADER])) {
            call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_csrf_rejected"))
            finish()
            return@intercept
        }
        // CSRF passed: now it is safe to extend the sliding idle deadline.
        DbExecution.blocking { sessions.resolve(call.browserCookieToken(env)!!, touchIdle = true) }
            ?.let { call.attributes.put(BrowserSessionAttributeKey, it) }
    }
}

fun Application.browserRoutes(env: Env, fishing: FishingService, sessions: BrowserSessionService) {
    val auth = AuthService(env, fishing)

    suspend fun ApplicationCall.respondWithSession(
        created: BrowserSessionService.Created,
    ) {
        val displayName = DbExecution.blocking { fishing.displayName(created.userId) }
        val language = DbExecution.blocking { fishing.userLanguage(created.userId) }
        setBrowserSessionCookie(env, created)
        respond(
            BrowserSessionDTO(
                authenticated = true,
                user = BrowserSessionUserDTO(
                    id = created.userId,
                    username = displayName,
                    needsNickname = displayName == null,
                    language = language,
                ),
                csrfToken = created.csrfToken,
                idleExpiresAt = created.idleExpiresAt.epochSecond,
                expiresAt = created.absoluteExpiresAt.epochSecond,
            )
        )
    }

    val oidc = TelegramOidcService(env, fishing)
    val googleOidc = GoogleOidcService(env, fishing)
    val telegramLinks = TelegramLinkService(env, fishing, auth)

    fun ApplicationCall.browserOriginAllowed(): Boolean = hasAllowedBrowserOrigin(env)

    routing {
        post("/api/browser/auth/password/register") {
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val req = try { call.receive<BrowserPasswordRegisterReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                DbExecution.blocking {
                    auth.registerPassword(
                        login = req.login,
                        password = req.password,
                        language = req.language,
                        refToken = req.ref,
                        deviceInfo = call.request.headers[HttpHeaders.UserAgent],
                        registrationSource = "browser_password",
                    )
                }
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.message))
            }
            val created = DbExecution.blocking {
                sessions.rotate(
                    call.browserCookieToken(env),
                    result.userId,
                    call.request.headers[HttpHeaders.UserAgent],
                )
            }
            call.respondWithSession(created)
        }

        post("/api/browser/auth/password/login") {
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val req = try { call.receive<BrowserPasswordLoginReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                DbExecution.blocking {
                    auth.loginPassword(
                        login = req.login,
                        password = req.password,
                        deviceInfo = call.request.headers[HttpHeaders.UserAgent],
                    )
                }
            } catch (e: AuthService.TooManyAttemptsException) {
                call.response.header(HttpHeaders.RetryAfter, e.retryAfterSeconds.toString())
                return@post call.respond(
                    HttpStatusCode.TooManyRequests,
                    TooManyAttemptsError("too_many_attempts", e.retryAfterSeconds),
                )
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to e.message))
            }
            val created = DbExecution.blocking {
                sessions.rotate(
                    call.browserCookieToken(env),
                    result.userId,
                    call.request.headers[HttpHeaders.UserAgent],
                )
            }
            call.respondWithSession(created)
        }

        post("/api/browser/auth/google") {
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val req = try { call.receive<BrowserGoogleAuthReq>() } catch (_: Exception) {
                return@post call.respond(HttpStatusCode.BadRequest)
            }
            val result = try {
                DbExecution.blocking {
                    auth.loginGoogle(
                        idToken = req.idToken,
                        refToken = req.ref,
                        deviceInfo = call.request.headers[HttpHeaders.UserAgent],
                        registrationSource = "browser_google",
                    )
                }
            } catch (e: AuthService.AuthException) {
                return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to e.message))
            }
            val created = DbExecution.blocking {
                sessions.rotate(
                    call.browserCookieToken(env),
                    result.userId,
                    call.request.headers[HttpHeaders.UserAgent],
                )
            }
            call.respondWithSession(created)
        }

        post("/api/browser/auth/telegram/start") {
            if (!oidc.enabled) {
                return@post call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "telegram_oidc_disabled"))
            }
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val ref = try { call.receive<BrowserTelegramStartReq>() } catch (_: Exception) { BrowserTelegramStartReq() }.ref
            val result = oidc.start(
                kind = TelegramOidcService.Kind.LOGIN,
                requesterUserId = null,
                refToken = ref,
                callbackUrl = telegramCallbackUrl(env),
            )
            call.setOidcBindingCookie(env, result.bindingCookieValue)
            call.respond(BrowserTelegramStartDTO(result.authorizationUrl, result.expiresAt.epochSecond))
        }

        post("/api/browser/auth/telegram/link/start") {
            if (!oidc.enabled) {
                return@post call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "telegram_oidc_disabled"))
            }
            val resolved = call.guardBrowserMutation(env, sessions) ?: return@post
            val result = oidc.start(
                kind = TelegramOidcService.Kind.LINK,
                requesterUserId = resolved.userId,
                refToken = null,
                callbackUrl = telegramCallbackUrl(env),
            )
            call.setOidcBindingCookie(env, result.bindingCookieValue)
            call.respond(BrowserTelegramStartDTO(result.authorizationUrl, result.expiresAt.epochSecond))
        }

        post("/api/browser/auth/telegram/bot/start") {
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val started = DbExecution.blocking { telegramLinks.startBrowserLogin() }
            call.respond(
                BrowserBotLoginStartDTO(
                    sessionToken = started.sessionToken,
                    telegramLink = started.telegramLink,
                    expiresAt = started.expiresAt.epochSecond,
                )
            )
        }

        get("/api/browser/auth/telegram/bot/status/{token}") {
            val token = call.parameters["token"]?.trim().orEmpty()
            if (token.isEmpty()) return@get call.respond(HttpStatusCode.BadRequest)
            val result = DbExecution.blocking { telegramLinks.pollBrowserLogin(token) }
            if (result.status != "authorized") {
                return@get call.respond(BrowserBotLoginStatusDTO(result.status, result.error))
            }
            val userId = result.userId ?: return@get call.respond(
                BrowserBotLoginStatusDTO("failed", "invalid_session"),
            )
            val created = DbExecution.blocking {
                sessions.rotate(
                    call.browserCookieToken(env),
                    userId,
                    call.request.headers[HttpHeaders.UserAgent],
                )
            }
            call.respondWithSession(created)
        }

        post("/api/browser/auth/google-oidc/start") {
            if (!googleOidc.enabled) {
                return@post call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "google_oidc_disabled"))
            }
            if (!call.browserOriginAllowed()) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "browser_origin_rejected"))
            }
            val ref = try { call.receive<BrowserTelegramStartReq>() } catch (_: Exception) { BrowserTelegramStartReq() }.ref
            val result = googleOidc.start(ref, googleCallbackUrl(env))
            call.setGoogleOidcBindingCookie(env, result.bindingCookieValue)
            call.respond(BrowserTelegramStartDTO(result.authorizationUrl, result.expiresAt.epochSecond))
        }

        get("/api/browser/auth/google-oidc/callback") {
            val binding = call.request.cookies[GoogleOidcService.BINDING_COOKIE]
            val result = googleOidc.handleCallback(
                state = call.request.queryParameters["state"],
                code = call.request.queryParameters["code"],
                errorParam = call.request.queryParameters["error"],
                bindingCookieValue = binding,
                callbackUrl = googleCallbackUrl(env),
            )
            call.clearGoogleOidcBindingCookie(env)
            val error = result.error
            if (error != null) return@get call.respondRedirect("/app?oidc_error=$error")
            val userId = result.userId ?: return@get call.respondRedirect("/app?oidc_error=invalid_state")
            val created = DbExecution.blocking {
                sessions.rotate(call.browserCookieToken(env), userId, call.request.headers[HttpHeaders.UserAgent])
            }
            call.setBrowserSessionCookie(env, created)
            call.respondRedirect("/app?oidc=google_login_ok")
        }

        get("/api/browser/auth/telegram/callback") {
            val binding = call.request.cookies[TelegramOidcService.BINDING_COOKIE]
            val currentUserId = call.resolveBrowserSession(env, sessions, touchIdle = false)?.userId
            val callbackUrl = telegramCallbackUrl(env)
            val result = oidc.handleCallback(
                state = call.request.queryParameters["state"],
                code = call.request.queryParameters["code"],
                errorParam = call.request.queryParameters["error"],
                bindingCookieValue = binding,
                callbackUrl = callbackUrl,
                currentBrowserUserId = currentUserId,
            )
            call.clearOidcBindingCookie(env)
            val error = result.error
            if (error != null) {
                val conflict = if (error == "telegram_already_bound") "&oidc_conflict=1" else ""
                return@get call.respondRedirect("/app?oidc_error=${error}$conflict")
            }
            val userId = result.userId ?: return@get call.respondRedirect("/app?oidc_error=invalid_state")
            val created = DbExecution.blocking {
                sessions.rotate(
                    call.browserCookieToken(env),
                    userId,
                    call.request.headers[HttpHeaders.UserAgent],
                )
            }
            call.setBrowserSessionCookie(env, created)
            val target = when (result.kind) {
                TelegramOidcService.Kind.LOGIN -> "/app?oidc=login_ok"
                TelegramOidcService.Kind.LINK -> "/app?oidc=link_ok"
            }
            call.respondRedirect(target)
        }

        get("/api/browser/session") {
            val token = call.browserCookieToken(env)
            val resolved = if (token == null) null else {
                DbExecution.blocking { sessions.resolve(token) }?.also {
                    call.attributes.put(BrowserSessionAttributeKey, it)
                }
            }
            if (resolved == null) {
                return@get call.respond(BrowserSessionDTO(authenticated = false))
            }
            val userId = DbExecution.blocking { fishing.touchAuthenticatedUserById(resolved.userId) }
                ?: return@get call.respond(BrowserSessionDTO(authenticated = false))
            val (displayName, language) = DbExecution.blocking {
                fishing.displayName(userId) to fishing.userLanguage(userId)
            }
            call.respond(
                BrowserSessionDTO(
                    authenticated = true,
                    user = BrowserSessionUserDTO(
                        id = userId,
                        username = displayName,
                        needsNickname = displayName == null,
                        language = language,
                    ),
                    csrfToken = resolved.csrfToken,
                    idleExpiresAt = resolved.idleExpiresAt.epochSecond,
                    expiresAt = resolved.absoluteExpiresAt.epochSecond,
                )
            )
        }

        post("/api/browser/logout") {
            call.attributes.getOrNull(BrowserSessionAttributeKey)
                ?: call.guardBrowserMutation(env, sessions)
                ?: return@post
            val token = call.browserCookieToken(env)
            if (token != null) DbExecution.blocking { sessions.revoke(token) }
            call.clearBrowserSessionCookie(env)
            call.respond(HttpStatusCode.NoContent)
        }

        post("/api/browser/logout-all") {
            val resolved = call.attributes.getOrNull(BrowserSessionAttributeKey)
                ?: call.guardBrowserMutation(env, sessions)
                ?: return@post
            DbExecution.blocking { sessions.revokeAllForUser(resolved.userId) }
            call.clearBrowserSessionCookie(env)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

@Serializable
data class BrowserTelegramStartReq(val ref: String? = null)

@Serializable
data class BrowserTelegramStartDTO(val authorizationUrl: String, val expiresAt: Long)

@Serializable
data class BrowserBotLoginStartDTO(
    val sessionToken: String,
    val telegramLink: String,
    val expiresAt: Long,
)

@Serializable
data class BrowserBotLoginStatusDTO(val status: String, val error: String? = null)

fun telegramCallbackUrl(env: Env): String = env.publicBaseUrl.trimEnd('/') + TelegramOidcService.CALLBACK_PATH

fun ApplicationCall.setOidcBindingCookie(env: Env, value: String) {
    response.cookies.append(
        Cookie(
            name = TelegramOidcService.BINDING_COOKIE,
            value = value,
            maxAge = TelegramOidcService.STATE_TTL.seconds.toInt(),
            path = "/api/browser/auth/telegram",
            secure = env.publicBaseUrl.startsWith("https", ignoreCase = true),
            httpOnly = true,
            extensions = mapOf("SameSite" to "Lax"),
        )
    )
}

fun ApplicationCall.clearOidcBindingCookie(env: Env) {
    response.cookies.append(
        Cookie(
            name = TelegramOidcService.BINDING_COOKIE,
            value = "",
            maxAge = 0,
            path = "/api/browser/auth/telegram",
            secure = env.publicBaseUrl.startsWith("https", ignoreCase = true),
            httpOnly = true,
            extensions = mapOf("SameSite" to "Lax"),
        )
    )
}

fun googleCallbackUrl(env: Env): String = env.publicBaseUrl.trimEnd('/') + GoogleOidcService.CALLBACK_PATH

fun ApplicationCall.setGoogleOidcBindingCookie(env: Env, value: String) {
    response.cookies.append(
        Cookie(name = GoogleOidcService.BINDING_COOKIE, value = value, maxAge = GoogleOidcService.STATE_TTL.seconds.toInt(),
            path = "/api/browser/auth/google-oidc", secure = env.publicBaseUrl.startsWith("https", ignoreCase = true),
            httpOnly = true, extensions = mapOf("SameSite" to "Lax"))
    )
}

fun ApplicationCall.clearGoogleOidcBindingCookie(env: Env) {
    response.cookies.append(
        Cookie(name = GoogleOidcService.BINDING_COOKIE, value = "", maxAge = 0,
            path = "/api/browser/auth/google-oidc", secure = env.publicBaseUrl.startsWith("https", ignoreCase = true),
            httpOnly = true, extensions = mapOf("SameSite" to "Lax"))
    )
}
