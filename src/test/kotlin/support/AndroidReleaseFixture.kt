package support

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object AndroidReleaseFixture {
    private val policy by lazy {
        val raw = checkNotNull(javaClass.classLoader.getResource("android-update-policy.json")).readText()
        Json.parseToJsonElement(raw).jsonObject
    }
    val versionCode: Int get() = policy.getValue("latestVersionCode").jsonPrimitive.content.toInt()
    val versionName: String get() = policy.getValue("latestVersionName").jsonPrimitive.content
}
