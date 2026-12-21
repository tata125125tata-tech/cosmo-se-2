package com.example.network

import com.example.model.Comic
import com.example.model.ComicChapter
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Faithful Kotlin port of the Xvcomic JS catalog parser.
 * Preserves exact API-provided chapter ordering and chapter image URLs/order.
 */
object ComicApiJsonParser {

    fun parseComicsArray(rawJson: String): List<Comic> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IllegalStateException("Unexpected response")
        }
        val root = try {
            JsonParser.parseString(trimmed)
        } catch (t: Throwable) {
            throw IllegalStateException("Unexpected response", t)
        }
        if (!root.isJsonArray) {
            throw IllegalStateException("Unexpected response")
        }
        val array = root.asJsonArray
        val comics = ArrayList<Comic>(array.size())
        for (i in 0 until array.size()) {
            comics.add(normalizeComic(array.get(i)))
        }
        return comics.sortedByDescending { it.createdAt }
    }

    fun normalizeComic(raw: JsonElement?): Comic {
        val r = record(raw)
        val rawChapters = r.get("chapters")
        val normalizedChapters = ArrayList<ComicChapter>()
        if (rawChapters != null && rawChapters.isJsonArray) {
            val chapterArray = rawChapters.asJsonArray
            for (i in 0 until chapterArray.size()) {
                val c = record(chapterArray.get(i))
                val images = strings(c.get("images"))
                if (images.isNotEmpty()) {
                    val rawName = stringOrNull(c.get("name"))
                    val name = if (!rawName.isNullOrEmpty()) rawName else "Chapter ${i + 1}"
                    normalizedChapters.add(ComicChapter(name = name, images = images))
                }
            }
        }
        val finalChapters = if (normalizedChapters.isEmpty()) {
            val fallbackImages = strings(r.get("images"))
            if (fallbackImages.isNotEmpty()) {
                listOf(ComicChapter(name = "Chapter 1", images = fallbackImages))
            } else {
                emptyList()
            }
        } else {
            normalizedChapters
        }

        return Comic(
            id = numberOrZero(r.get("id")),
            title = stringOrNull(r.get("title")) ?: "Untitled",
            coverUrl = stringOrNull(r.get("cover_url")) ?: "",
            tags = strings(r.get("tags")),
            chapters = finalChapters,
            createdAt = numberOrZero(r.get("created_at"))
        )
    }

    internal fun strings(value: JsonElement?): List<String> {
        if (value == null || !value.isJsonArray) return emptyList()
        val array = value.asJsonArray
        val result = ArrayList<String>(array.size())
        for (i in 0 until array.size()) {
            val item = array.get(i)
            if (item != null && item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                val s = item.asString
                if (s.isNotEmpty()) {
                    result.add(s)
                }
            }
        }
        return result
    }

    internal fun record(value: JsonElement?): JsonObject {
        return if (value != null && value.isJsonObject) value.asJsonObject else JsonObject()
    }

    private fun stringOrNull(value: JsonElement?): String? {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isString) return null
        return value.asString
    }

    private fun numberOrZero(value: JsonElement?): Long {
        if (value == null || !value.isJsonPrimitive) return 0L
        val prim = value.asJsonPrimitive
        return when {
            prim.isNumber -> {
                val d = prim.asDouble
                if (d.isFinite()) d.toLong() else 0L
            }
            prim.isString -> {
                val s = prim.asString.trim()
                if (s.isEmpty()) 0L else s.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong() ?: 0L
            }
            prim.isBoolean -> if (prim.asBoolean) 1L else 0L
            else -> 0L
        }
    }
}
