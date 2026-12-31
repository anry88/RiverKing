package app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BotRoutesTest {
    @Test
    fun `bait book keywords match only a whole command`() {
        for (word in listOf("крафт", "мастерская", "craft", "crafting", "workshop"))
            assertEquals("/craft", baitKeywordCommand(word))
        for (word in listOf("садок", "keepnet")) assertEquals("/keepnet", baitKeywordCommand(word))
        for (word in listOf("гайд", "справочник", "guide")) assertEquals("/guide", baitKeywordCommand(word))
        assertNull(baitKeywordCommand("где садок"))
        assertNull(baitKeywordCommand("/craft"))
    }

    @Test
    fun `direct start button is opt-in and requires https`() {
        val staging = "https://staging.example.test/"
        assertEquals(
            """{"inline_keyboard":[[{"text":"Open","web_app":{"url":"https://staging.example.test/app"}}]]}""",
            startAppButtonMarkup("Open", "testbot", staging, true),
        )
        val ordinary = """{"inline_keyboard":[[{"text":"Open","url":"https://t.me/testbot?startapp"}]]}"""
        assertEquals(ordinary, startAppButtonMarkup("Open", "testbot", staging, false))
        assertEquals(ordinary, startAppButtonMarkup("Open", "testbot", "http://localhost:8080", true))
    }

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
    fun `path labels group auth tokens and fishing recovery by route`() {
        val cases = mapOf(
            "/api/auth/telegram/mobile/status/SYNTHETIC" to "/api/auth/telegram/mobile/status/{token}",
            "/api/auth/telegram/link/status/SYNTHETIC" to "/api/auth/telegram/link/status/{token}",
            "/api/browser/%61uth/telegram/bot/status/SYNTHETIC" to "/api/browser/auth/telegram/bot/status/{token}",
            "/api/browser/auth/future/SYNTHETIC" to "/api/browser/auth/{other}",
            "/api/browser/auth/telegram/callback?state=SYNTHETIC" to "/api/browser/auth/telegram/callback",
            "/api/cast?unused=SYNTHETIC" to "/api/cast",
            "/api/fishing/v2/start" to "/api/fishing/v2/start",
            "/api/fishing/v2/one" to "/api/fishing/v2/{castId}",
            "/api/fishing/v2/two/hook" to "/api/fishing/v2/{castId}/hook",
            "/api/fishing/v2/three/finish" to "/api/fishing/v2/{castId}/finish",
            "/api/fishing/v2/four/abandon" to "/api/fishing/v2/{castId}/abandon",
            "/api/fishing/v2/four/unrecognized" to "/api/fishing/v2/{other}",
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
