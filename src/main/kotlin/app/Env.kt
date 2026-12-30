package app

import java.io.File
import java.util.Properties

data class Env(
    val botToken: String,
    val telegramWebhookSecret: String,
    val publicBaseUrl: String,
    val itchProjectUrl: String,
    val playStoreUrl: String,
    val androidDirectDownloadUrl: String,
    val dbUrl: String,
    val dbUser: String,
    val dbPass: String,
    val dbMaxPoolSize: Int,
    val dbMinIdle: Int,
    val dbConnectionTimeoutMs: Long,
    val dbIdleTimeoutMs: Long,
    val dbMaxLifetimeMs: Long,
    val dbLeakDetectionThresholdMs: Long,
    val dbDispatcherThreads: Int,
    val port: Int,
    val devMode: Boolean,
    val adminTgId: Long,
    val providerToken: String,
    val botName: String,
    val tgAnalyticsToken: String,
    val tgAnalyticsScriptUrl: String,
    val tgAnalyticsAppName: String,
    val authTokenSecret: String,
    val authAccessTokenTtlMinutes: Long,
    val authRefreshTokenTtlDays: Long,
    val adminApiToken: String,
    val googleAuthClientId: String,
    val telegramOidcClientId: String = "",
    val telegramOidcClientSecret: String = "",
    val telegramOidcEnabled: Boolean = false,
    val googlePlayPackageName: String,
    val googlePlayServiceAccountFile: String,
    val eventAssetsDir: String,
    val browserSessionIdleTtlMinutes: Long = 43_200L,
    val browserSessionAbsoluteTtlDays: Long = 90L,
    val browserSessionCookieName: String = "rksid",
    val browserAllowedOrigins: List<String> = emptyList(),
    val authLoginMaxAttempts: Int = 10,
    val authLoginWindowMinutes: Long = 15,
    val telegramDirectPrivateAppButton: Boolean = false,
    val durableFishingWebEnabled: Boolean = false,
    val baitCatalogEnabled: Boolean = false,
    val baitFishingEnabled: Boolean = false,
    val baitTesterIds: Set<Long>? = null,
) {
    companion object {
        private const val DEFAULT_ITCH_PROJECT_URL = "https://anry88.itch.io/river-king"

        fun fromConfig(
            path: String = System.getenv("CONFIG_PATH")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "config.properties"
        ): Env {
            val props = Properties()
            val loaded = loadProperties(path, props)
            if (!loaded && System.getenv("CONFIG_PATH")?.trim()?.isNotEmpty() == true) {
                error("config file $path not found")
            }

            fun configuredValue(vararg names: String): String? {
                names.forEach { name ->
                    props.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                }
                names.forEach { name ->
                    System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                }
                return null
            }
            fun environmentOverrideValue(vararg names: String): String? {
                names.forEach { name ->
                    System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                }
                names.forEach { name ->
                    props.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                }
                return null
            }
            val testers = (System.getenv("BAIT_TESTER_IDS") ?: props.getProperty("BAIT_TESTER_IDS"))?.split(',')?.map {
                it.trim().toLong().also { id -> require(id > 0) }
            }?.toSet()
            return Env(
                botToken = configuredValue("BOT_TOKEN") ?: error("BOT_TOKEN required"),
                telegramWebhookSecret =
                    configuredValue("TELEGRAM_WEBHOOK_SECRET", "WEBHOOK_SECRET")
                        ?: "dev-secret",
                publicBaseUrl = configuredValue("PUBLIC_BASE_URL") ?: error("PUBLIC_BASE_URL required"),
                itchProjectUrl =
                    configuredValue("RIVERKING_ITCH_PROJECT_URL", "ITCH_PROJECT_URL")
                        ?: DEFAULT_ITCH_PROJECT_URL,
                playStoreUrl = configuredValue("RIVERKING_PLAY_STORE_URL", "PLAY_STORE_URL") ?: "",
                androidDirectDownloadUrl =
                    configuredValue("RIVERKING_ANDROID_DIRECT_DOWNLOAD_URL", "ANDROID_DIRECT_DOWNLOAD_URL")
                        ?: "",
                dbUrl = environmentOverrideValue("DATABASE_URL") ?: "jdbc:sqlite:/data/riverking.db",
                dbUser = environmentOverrideValue("DATABASE_USER") ?: "postgres",
                dbPass = environmentOverrideValue("DATABASE_PASSWORD") ?: "postgres",
                dbMaxPoolSize = environmentOverrideValue("DATABASE_MAX_POOL_SIZE")?.toIntOrNull()?.coerceAtLeast(1) ?: 10,
                dbMinIdle = environmentOverrideValue("DATABASE_MIN_IDLE")?.toIntOrNull()?.coerceAtLeast(0) ?: 2,
                dbConnectionTimeoutMs =
                    environmentOverrideValue("DATABASE_CONNECTION_TIMEOUT_MS")?.toLongOrNull()?.coerceAtLeast(250L) ?: 3000L,
                dbIdleTimeoutMs =
                    environmentOverrideValue("DATABASE_IDLE_TIMEOUT_MS")?.toLongOrNull()?.coerceAtLeast(0L) ?: 600000L,
                dbMaxLifetimeMs =
                    environmentOverrideValue("DATABASE_MAX_LIFETIME_MS")?.toLongOrNull()?.coerceAtLeast(30000L) ?: 1800000L,
                dbLeakDetectionThresholdMs =
                    environmentOverrideValue("DATABASE_LEAK_DETECTION_THRESHOLD_MS")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                dbDispatcherThreads =
                    environmentOverrideValue("DATABASE_DISPATCHER_THREADS")?.toIntOrNull()?.coerceAtLeast(1) ?: 10,
                port = configuredValue("PORT")?.toIntOrNull() ?: 8080,
                devMode = configuredValue("DEV_MODE")?.equals("true", ignoreCase = true) ?: false,
                adminTgId = configuredValue("ADMIN_TG_ID")?.toLongOrNull() ?: 0L,
                providerToken = configuredValue("PROVIDER_TOKEN") ?: "stars",
                botName = configuredValue("BOT_NAME") ?: error("BOT_NAME required"),
                tgAnalyticsToken = configuredValue("TG_ANALYTICS_TOKEN") ?: "",
                tgAnalyticsScriptUrl = configuredValue("TG_ANALYTICS_SCRIPT_URL") ?: "",
                tgAnalyticsAppName = configuredValue("TG_ANALYTICS_APP_NAME") ?: "",
                authTokenSecret = configuredValue("AUTH_TOKEN_SECRET")
                    ?: configuredValue("BOT_TOKEN")
                    ?: error("AUTH_TOKEN_SECRET required"),
                authAccessTokenTtlMinutes = configuredValue("AUTH_ACCESS_TOKEN_TTL_MINUTES")?.toLongOrNull() ?: 60L,
                authRefreshTokenTtlDays = configuredValue("AUTH_REFRESH_TOKEN_TTL_DAYS")?.toLongOrNull() ?: 30L,
                // A closed test must never inherit an operator token from the production configuration.
                adminApiToken = configuredValue(if (testers == null) "ADMIN_API_TOKEN" else "BAIT_TEST_ADMIN_API_TOKEN").orEmpty(),
                googleAuthClientId = configuredValue("GOOGLE_AUTH_CLIENT_ID") ?: "",
                telegramOidcClientId = configuredValue("TELEGRAM_OIDC_CLIENT_ID", "TELEGRAM_LOGIN_CLIENT_ID") ?: "",
                telegramOidcClientSecret = configuredValue("TELEGRAM_OIDC_CLIENT_SECRET", "TELEGRAM_LOGIN_CLIENT_SECRET") ?: "",
                googlePlayPackageName = configuredValue("GOOGLE_PLAY_PACKAGE_NAME") ?: "",
                googlePlayServiceAccountFile = configuredValue("GOOGLE_PLAY_SERVICE_ACCOUNT_FILE") ?: "",
                eventAssetsDir = configuredValue("EVENT_ASSETS_DIR") ?: "data/event-assets",
                telegramOidcEnabled = configuredValue("TELEGRAM_OIDC_ENABLED")?.equals("true", ignoreCase = true)
                    ?: (
                        (configuredValue("TELEGRAM_OIDC_CLIENT_ID", "TELEGRAM_LOGIN_CLIENT_ID")?.isNotBlank() == true) &&
                            (configuredValue("TELEGRAM_OIDC_CLIENT_SECRET", "TELEGRAM_LOGIN_CLIENT_SECRET")?.isNotBlank() == true)
                        ),
                browserSessionIdleTtlMinutes =
                    configuredValue("BROWSER_SESSION_IDLE_TTL_MINUTES")?.toLongOrNull()?.coerceAtLeast(1L) ?: 43_200L,
                browserSessionAbsoluteTtlDays =
                    configuredValue("BROWSER_SESSION_ABSOLUTE_TTL_DAYS")?.toLongOrNull()?.coerceAtLeast(1L) ?: 90L,
                browserSessionCookieName =
                    configuredValue("BROWSER_SESSION_COOKIE_NAME")
                        ?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{1,64}$")) }
                        ?: "rksid",
                browserAllowedOrigins =
                    configuredValue("BROWSER_ALLOWED_ORIGINS")
                        ?.split(',')
                        ?.map { it.trim().trimEnd('/') }
                        ?.filter { it.isNotEmpty() }
                        ?: emptyList(),
                authLoginMaxAttempts =
                    configuredValue("AUTH_LOGIN_MAX_ATTEMPTS")?.toIntOrNull()?.coerceIn(1, 1_000) ?: 10,
                authLoginWindowMinutes =
                    configuredValue("AUTH_LOGIN_WINDOW_MINUTES")?.toLongOrNull()?.coerceIn(1L, 1_440L) ?: 15L,
                baitTesterIds = testers,
                baitFishingEnabled = environmentOverrideValue("BAIT_FISHING_ENABLED").equals("true", ignoreCase = true),
                baitCatalogEnabled = environmentOverrideValue("BAIT_CATALOG_ENABLED").equals("true", ignoreCase = true),
                durableFishingWebEnabled = configuredValue("DURABLE_FISHING_WEB_ENABLED").equals("true", ignoreCase = true),
                telegramDirectPrivateAppButton = configuredValue("TELEGRAM_DIRECT_PRIVATE_APP_BUTTON").equals("true", ignoreCase = true),
            ).also { env ->
                if (env.baitTesterIds != null || env.dbUrl.substringBefore('?').endsWith("/riverking_bait_test")) {
                    require(!env.baitTesterIds.isNullOrEmpty()) { "Closed test requires BAIT_TESTER_IDS" }
                    require(!env.devMode && env.baitFishingEnabled && env.botName.equals("PoGoVoteBot", true))
                    require(env.dbUrl.substringBefore('?').endsWith("/riverking_bait_test")) {
                        "Closed test requires its own riverking_bait_test database"
                    }
                }
            }
        }

        private fun loadProperties(path: String, props: Properties): Boolean {
            val file = File(path)
            if (file.isFile) {
                file.inputStream().use { props.load(it) }
                return true
            }

            Env::class.java.classLoader.getResourceAsStream(path)?.use {
                props.load(it)
                return true
            }

            return false
        }
    }
}
