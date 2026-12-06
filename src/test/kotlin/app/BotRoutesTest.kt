package app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BotRoutesTest {
    @Test
    fun `start analytics uses fixed categories and never includes the argument`() {
        val cases = mapOf(
            null to "direct",
            "blogin_SYNTHETIC" to "browser_login",
            "login_SYNTHETIC" to "mobile_login",
            "link_SYNTHETIC" to "telegram_link",
            "campaign_SYNTHETIC" to "deep_link",
        )
        for ((payload, category) in cases) {
            val labels = telegramStartMetricLabels(payload, TelegramAuthStart.classify(payload))
            assertEquals(mapOf("start_kind" to category), labels)
        }
    }

    @Test
    fun `path labels are stable across browser and mobile auth while gameplay is unchanged`() {
        val cases = mapOf(
            "/api/auth/telegram/mobile/status/SYNTHETIC" to "/api/auth/telegram/mobile/status/{token}",
            "/api/auth/telegram/link/status/SYNTHETIC" to "/api/auth/telegram/link/status/{token}",
            "/api/browser/%61uth/telegram/bot/status/SYNTHETIC" to "/api/browser/auth/telegram/bot/status/{token}",
            "/api/browser/auth/future/SYNTHETIC" to "/api/browser/auth/{other}",
            "/api/browser/auth/telegram/callback?state=SYNTHETIC" to "/api/browser/auth/telegram/callback",
            "/api/cast?unused=SYNTHETIC" to "/api/cast",
            "/bot" to "/bot",
        )
        for ((request, label) in cases) assertEquals(label, authSafeTelemetryPath(request))
    }

    @Test
    fun `parse new format invoice payload`() {
        val payload = "pack=abc;user=123"
        val result = parseInvoicePayload(payload, 123)
        assertEquals("abc", result)
    }

    @Test
    fun `parse old format invoice payload`() {
        val payload = "pack_abc"
        val result = parseInvoicePayload(payload, 123)
        assertEquals("abc", result)
    }

    @Test
    fun `reject mismatched user in payload`() {
        val payload = "pack=abc;user=456"
        val result = parseInvoicePayload(payload, 123)
        assertNull(result)
    }
}
