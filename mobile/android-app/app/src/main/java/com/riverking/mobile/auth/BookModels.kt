package com.riverking.mobile.auth

import kotlinx.serialization.Serializable

@Serializable
data class BookRow(
    val label: String, val detail: String = "", val target: String? = null,
    val group: String = "", val image: String? = null, val lureId: Long? = null,
    val effectiveness: String? = null,
    val caughtHere: Boolean? = null,
    val locationImageUrl: String? = null,
)

@Serializable
data class BatchQuote(
    val version: Int, val lureId: Long, val batches: Int, val quantity: Long, val availableBatches: Int,
)

@Serializable
data class BookFilter(val group: String, val label: String)

@Serializable
data class BookPage(
    val title: String, val intro: String, val rows: List<BookRow>,
    val quote: BatchQuote? = null,
    val filters: List<BookFilter> = emptyList(),
)

@Serializable
data class CraftOrder(val version: Int, val lureId: Long, val batches: Int, val operationId: String)

@Serializable
data class Crafted(val quantity: Int)
