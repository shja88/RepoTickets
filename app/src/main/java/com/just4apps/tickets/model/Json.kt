package com.just4apps.tickets.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

fun JsonObject.field(name: String): JsonElement = this[name] ?: JsonNull
fun JsonObject.text(name: String): String = field(name).asText()
fun JsonElement.asText(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
