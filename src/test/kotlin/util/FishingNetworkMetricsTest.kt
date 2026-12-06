package util

import app.AuthChannel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class FishingNetworkMetricsTest {
    @Test
    fun `start request reports bounded cumulative latency by verified channel and outcome`() {
        val metric = "fishing_start_request_duration_seconds"
        val count = """${metric}_count{client="mini_app",result="ok"}"""
        val upper = """${metric}_bucket{client="mini_app",le="0.25",result="ok"}"""
        val lower = """${metric}_bucket{client="mini_app",le="0.05",result="ok"}"""
        val dumpBefore = Metrics.dump()
        fun value(dump: String, key: String) =
            dump.lineSequence().firstOrNull { it.startsWith(key + " ") }
                ?.substringAfterLast(' ')?.toDouble() ?: 0.0

        FishingNetworkMetrics.recordStart(AuthChannel.TELEGRAM_MINI_APP, FishingNetworkMetrics.Result.OK, 220_000_000)
        FishingNetworkMetrics.recordStart(null, FishingNetworkMetrics.Result.UNAUTHORIZED, 1_000_000)
        val dump = Metrics.dump()
        kotlin.test.assertEquals(value(dumpBefore, count) + 1, value(dump, count))
        kotlin.test.assertEquals(value(dumpBefore, upper) + 1, value(dump, upper))
        kotlin.test.assertEquals(value(dumpBefore, lower), value(dump, lower))
        assertContains(dump, """${metric}_count{client="unknown",result="unauthorized"}""")
        assertFalse(dump.lineSequence().filter { it.startsWith(metric) }.any { "user" in it || "session" in it || "url=" in it })
    }
}
