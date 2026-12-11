package com.riverking.mobile.ui

import kotlinx.serialization.json.Json

private object FishDisplayNames {
    val russian: Map<String, String> by lazy {
        checkNotNull(javaClass.getResourceAsStream("/fish-names-ru.json"))
            .bufferedReader().use { Json.decodeFromString<Map<String, String>>(it.readText()) }
    }
}

internal fun fishDisplayName(name: String): String = FishDisplayNames.russian[name] ?: name
