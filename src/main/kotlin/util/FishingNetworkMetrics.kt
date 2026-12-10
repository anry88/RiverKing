package util

import app.AuthChannel

// Fixed vocabulary only: no account IDs, sessions, request URLs or raw errors.
internal object FishingNetworkMetrics {
    enum class Result { OK, REJECTED, UNAUTHORIZED, ERROR }
    private val bounds = listOf(0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 15.0)

    fun recordStart(channel: AuthChannel?, result: Result, elapsedNanos: Long) {
        val client = when (channel) {
            AuthChannel.BROWSER -> "browser"
            AuthChannel.TELEGRAM_MINI_APP -> "mini_app"
            AuthChannel.BEARER -> "bearer"
            AuthChannel.DEV -> "development"
            null -> "unknown"
        }
        val tags = mapOf("client" to client, "result" to result.name.lowercase())
        val seconds = elapsedNanos.coerceAtLeast(0).toDouble() / 1_000_000_000
        val metric = "fishing_start_request_duration_seconds"
        for (bound in bounds) {
            if (seconds <= bound) Metrics.counter("${metric}_bucket", tags + ("le" to bound.toString()))
        }
        Metrics.counter("${metric}_bucket", tags + ("le" to "+Inf"))
        Metrics.counter("${metric}_count", tags)
        Metrics.counter("${metric}_sum", tags, seconds)
    }
}
