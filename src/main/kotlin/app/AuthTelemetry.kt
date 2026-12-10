package app

import io.ktor.http.decodeURLPart

private const val AUTH_ROOT = "/api/auth"
private const val BROWSER_AUTH_ROOT = "/api/browser/auth"
private const val FISHING_ROOT = "/api/fishing/v2"
private val authStaticPaths = setOf(
    "$AUTH_ROOT/telegram",
    "$AUTH_ROOT/telegram/mobile/start",
    "$AUTH_ROOT/telegram/link/start",
    "$AUTH_ROOT/google",
    "$AUTH_ROOT/password/register",
    "$AUTH_ROOT/password/login",
    "$AUTH_ROOT/refresh",
    "$AUTH_ROOT/logout",
    "$BROWSER_AUTH_ROOT/password/register",
    "$BROWSER_AUTH_ROOT/password/login",
    "$BROWSER_AUTH_ROOT/telegram/bot/start",
    "$BROWSER_AUTH_ROOT/telegram/callback",
)
private val authTokenPaths = listOf(
    "$AUTH_ROOT/telegram/mobile/status",
    "$AUTH_ROOT/telegram/link/status",
    "$BROWSER_AUTH_ROOT/telegram/bot/status",
)

/** Preserve established gameplay labels; use only fixed labels inside auth namespaces. */
internal fun authSafeTelemetryPath(rawPath: String): String {
    val path = rawPath.substringBefore('?')
    val normalized = try {
        "/" + path.decodeURLPart().split('/').filter(String::isNotEmpty).joinToString("/")
    } catch (_: IllegalArgumentException) {
        return "/{unclassified}"
    }
    if (normalized in authStaticPaths) return normalized
    authTokenPaths.firstOrNull { normalized == it || normalized.startsWith("$it/") }
        ?.let { return "$it/{token}" }
    if (normalized == BROWSER_AUTH_ROOT || normalized.startsWith("$BROWSER_AUTH_ROOT/")) {
        return "$BROWSER_AUTH_ROOT/{other}"
    }
    if (normalized == AUTH_ROOT || normalized.startsWith("$AUTH_ROOT/")) {
        return "$AUTH_ROOT/{other}"
    }
    if (normalized == "$FISHING_ROOT/start") return normalized
    if (normalized.startsWith("$FISHING_ROOT/")) {
        val segments = normalized.removePrefix("$FISHING_ROOT/").split('/')
        return when {
            segments.size == 1 -> "$FISHING_ROOT/{castId}"
            segments.size == 2 && segments[1] == "hook" -> "$FISHING_ROOT/{castId}/hook"
            segments.size == 2 && segments[1] == "finish" -> "$FISHING_ROOT/{castId}/finish"
            segments.size == 2 && segments[1] == "abandon" -> "$FISHING_ROOT/{castId}/abandon"
            else -> "$FISHING_ROOT/{other}"
        }
    }
    return path
}

internal enum class TelegramAuthStart(val prefix: String, val kind: String) {
    BROWSER_LOGIN("blogin_", "browser_login"),
    MOBILE_LOGIN("login_", "mobile_login"),
    LINK("link_", "telegram_link");

    companion object {
        fun classify(payload: String?): TelegramAuthStart? =
            entries.firstOrNull { payload?.startsWith(it.prefix) == true }
    }
}

internal fun telegramStartMetricLabels(payload: String?, authStart: TelegramAuthStart?): Map<String, String> =
    mapOf("start_kind" to (authStart?.kind ?: if (payload.isNullOrBlank()) "direct" else "deep_link"))
