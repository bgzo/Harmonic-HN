package com.simon.harmonichackernews.translation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull

internal object AiTranslationPrompt {
    private const val MAX_CHUNK_CHARS = 6_000

    fun system(languageName: String, languageCode: String): String =
        "You are a translation engine. Translate every string in the JSON array to $languageName ($languageCode). " +
            "Preserve meaning, tone, names, placeholders, URLs, code identifiers, and formatting. " +
            "Return only a JSON array of translated strings with the same length and order, with no explanation."

    fun input(segments: List<String>): String = buildJsonArray {
        segments.forEach { add(JsonPrimitive(it)) }
    }.toString()

    fun chunks(segments: List<String>): List<List<String>> = buildList {
        var current = mutableListOf<String>()
        var length = 0
        for (segment in segments) {
            if (current.isNotEmpty() && length + segment.length > MAX_CHUNK_CHARS) {
                add(current)
                current = mutableListOf()
                length = 0
            }
            current.add(segment)
            length += segment.length
        }
        if (current.isNotEmpty()) add(current)
    }

    fun parse(response: String, expected: Int): List<String> {
        val trimmed = response.trim().removeCodeFence()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start >= 0 && end > start) {
            val parsed = runCatching {
                Json.parseToJsonElement(trimmed.substring(start, end + 1)) as? JsonArray
            }.getOrNull()
            val values = parsed?.map { element ->
                (element as? JsonPrimitive)?.contentOrNull
            }
            if (values != null && values.size == expected && values.all { it != null && it.isNotBlank() }) {
                return values.filterNotNull()
            }
        }
        if (expected == 1 && '[' !in trimmed && trimmed.isNotBlank()) return listOf(trimmed)
        throw IllegalStateException("Could not parse AI translation response")
    }

    private fun String.removeCodeFence(): String {
        val trimmed = trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstLineEnd = trimmed.indexOf('\n').takeIf { it >= 0 } ?: return trimmed
        val withoutHeader = trimmed.substring(firstLineEnd + 1)
        val fenceStart = withoutHeader.lastIndexOf("```")
        return if (fenceStart >= 0) withoutHeader.substring(0, fenceStart).trim() else withoutHeader.trim()
    }
}
