package com.example.network

import com.example.model.VideoActionResponse
import com.example.model.VideoCategoryDto
import com.example.model.VideoDto
import com.example.model.asBooleanOrNull
import com.example.model.asLongOrNull
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.ResponseBody
import retrofit2.Response

object VideoApiJsonParser {

    private val gson = Gson()

    data class RawInspection(
        val httpCode: Int,
        val isSuccessful: Boolean,
        val rawBody: String,
        val rootElement: JsonElement?,
        val structureSummary: String,
        val apiSuccessFlag: Boolean?,
        val apiErrorMessage: String?,
        val hasMore: Boolean?
    )

    data class ParsedVideosPayload(
        val inspection: RawInspection,
        val dtos: List<VideoDto>,
        val itemParseErrors: Int
    )

    data class ParsedCategoriesPayload(
        val inspection: RawInspection,
        val dtos: List<VideoCategoryDto>,
        val itemParseErrors: Int
    )

    data class ParsedTagsPayload(
        val inspection: RawInspection,
        val tags: List<String>
    )

    fun inspectResponse(endpoint: String, response: Response<ResponseBody>): RawInspection {
        val code = response.code()
        val rawBody = runCatching {
            if (response.isSuccessful) {
                response.body()?.string()
            } else {
                response.errorBody()?.string() ?: response.body()?.string()
            }
        }.getOrElse { err ->
            VideoApiLogger.e("[$endpoint] HTTP $code failed reading body", err)
            null
        }.orEmpty()

        if (rawBody.isBlank()) {
            val summary = "empty body (bytes=0)"
            VideoApiLogger.w("[$endpoint] HTTP $code -> $summary")
            return RawInspection(
                httpCode = code,
                isSuccessful = response.isSuccessful,
                rawBody = "",
                rootElement = null,
                structureSummary = summary,
                apiSuccessFlag = null,
                apiErrorMessage = if (!response.isSuccessful) "HTTP $code empty response" else null,
                hasMore = null
            )
        }

        val parsed = runCatching { JsonParser.parseString(rawBody) }
        if (parsed.isFailure) {
            val err = parsed.exceptionOrNull()
            val preview = rawBody.take(200).replace('\n', ' ')
            val summary = "invalid JSON (bytes=${rawBody.length}, preview=\"$preview\")"
            VideoApiLogger.e("[$endpoint] HTTP $code JSON syntax error -> $summary", err)
            return RawInspection(
                httpCode = code,
                isSuccessful = response.isSuccessful,
                rawBody = rawBody,
                rootElement = null,
                structureSummary = summary,
                apiSuccessFlag = null,
                apiErrorMessage = "Invalid JSON response from server",
                hasMore = null
            )
        }

        val root = parsed.getOrNull()
        val structure = describeStructure(root)
        val obj = root?.takeIf { it.isJsonObject }?.asJsonObject
        val successFlag = obj?.get("success")?.asBooleanOrNull()
        val errorMessage = obj?.get("error")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
        val hasMoreFlag = obj?.get("has_more")?.asBooleanOrNull()

        if (response.isSuccessful && successFlag != false) {
            VideoApiLogger.d("[$endpoint] HTTP $code structure -> $structure")
        } else {
            VideoApiLogger.w(
                "[$endpoint] HTTP $code non-ok response -> $structure" +
                    (errorMessage?.let { " error=\"$it\"" } ?: "")
            )
        }

        return RawInspection(
            httpCode = code,
            isSuccessful = response.isSuccessful,
            rawBody = rawBody,
            rootElement = root,
            structureSummary = structure,
            apiSuccessFlag = successFlag,
            apiErrorMessage = errorMessage,
            hasMore = hasMoreFlag
        )
    }

    fun parseVideos(endpoint: String, response: Response<ResponseBody>): ParsedVideosPayload {
        val inspection = inspectResponse(endpoint, response)
        val root = inspection.rootElement ?: return ParsedVideosPayload(inspection, emptyList(), 0)

        val array = extractArray(root, listOf("videos", "data", "results", "items"))
        if (array == null) {
            VideoApiLogger.w("[$endpoint] Expected videos JSON array but found: ${inspection.structureSummary}")
            return ParsedVideosPayload(inspection, emptyList(), 0)
        }

        val list = ArrayList<VideoDto>(array.size())
        var errors = 0
        array.forEachIndexed { index, element ->
            if (!element.isJsonObject) {
                errors++
                VideoApiLogger.w("[$endpoint] Video item[$index] is not a JSON object: $element")
                return@forEachIndexed
            }
            val parsedItem = runCatching { gson.fromJson(element, VideoDto::class.java) }
            if (parsedItem.isSuccess) {
                parsedItem.getOrNull()?.let { list.add(it) }
            } else {
                errors++
                VideoApiLogger.e(
                    "[$endpoint] Failed parsing video item[$index] keys=${element.asJsonObject.keySet()}",
                    parsedItem.exceptionOrNull()
                )
            }
        }
        return ParsedVideosPayload(inspection, list, errors)
    }

    fun parseCategories(endpoint: String, response: Response<ResponseBody>): ParsedCategoriesPayload {
        val inspection = inspectResponse(endpoint, response)
        val root = inspection.rootElement ?: return ParsedCategoriesPayload(inspection, emptyList(), 0)

        val array = extractArray(root, listOf("categories", "data", "results", "items"))
        if (array == null) {
            VideoApiLogger.w("[$endpoint] Expected categories JSON array but found: ${inspection.structureSummary}")
            return ParsedCategoriesPayload(inspection, emptyList(), 0)
        }

        val list = ArrayList<VideoCategoryDto>(array.size())
        var errors = 0
        array.forEachIndexed { index, element ->
            if (!element.isJsonObject) {
                errors++
                VideoApiLogger.w("[$endpoint] Category item[$index] is not a JSON object: $element")
                return@forEachIndexed
            }
            val parsedItem = runCatching { gson.fromJson(element, VideoCategoryDto::class.java) }
            if (parsedItem.isSuccess) {
                parsedItem.getOrNull()?.let { list.add(it) }
            } else {
                errors++
                VideoApiLogger.e(
                    "[$endpoint] Failed parsing category item[$index] keys=${element.asJsonObject.keySet()}",
                    parsedItem.exceptionOrNull()
                )
            }
        }
        return ParsedCategoriesPayload(inspection, list, errors)
    }

    fun parseTags(endpoint: String, response: Response<ResponseBody>): ParsedTagsPayload {
        val inspection = inspectResponse(endpoint, response)
        val root = inspection.rootElement ?: return ParsedTagsPayload(inspection, emptyList())

        val array = extractArray(root, listOf("tags", "data", "results", "items"))
            ?: return ParsedTagsPayload(inspection, emptyList())

        val result = ArrayList<String>(array.size())
        array.forEachIndexed { index, element ->
            val tagText = when {
                element.isJsonPrimitive -> element.asString.trim()
                element.isJsonObject -> element.asJsonObject.get("name")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.trim()
                else -> {
                    VideoApiLogger.w("[$endpoint] Unexpected tag element at [$index]: $element")
                    null
                }
            }
            if (!tagText.isNullOrBlank()) {
                result.add(tagText)
            }
        }
        return ParsedTagsPayload(inspection, result)
    }

    fun parseActionResponse(endpoint: String, response: Response<ResponseBody>): VideoActionResponse? {
        val inspection = inspectResponse(endpoint, response)
        val root = inspection.rootElement ?: return null
        if (!root.isJsonObject) return null
        return runCatching { gson.fromJson(root, VideoActionResponse::class.java) }
            .onFailure { err -> VideoApiLogger.e("[$endpoint] Failed parsing action response", err) }
            .getOrNull()
    }

    private fun extractArray(root: JsonElement, candidateKeys: List<String>): JsonArray? {
        if (root.isJsonArray) return root.asJsonArray
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject

        for (key in candidateKeys) {
            val child = obj.get(key) ?: continue
            if (child.isJsonArray) return child.asJsonArray
            if (child.isJsonObject) {
                val nestedObj = child.asJsonObject
                for (nestedKey in candidateKeys) {
                    val nested = nestedObj.get(nestedKey)
                    if (nested != null && nested.isJsonArray) return nested.asJsonArray
                }
            }
        }
        return null
    }

    internal fun describeStructure(root: JsonElement?): String {
        if (root == null || root.isJsonNull) return "null"
        if (root.isJsonArray) {
            val arr = root.asJsonArray
            val sampleKeys = arr.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject?.keySet()?.joinToString(",")
            return "JsonArray(size=${arr.size()}" + (sampleKeys?.let { ", sampleKeys=[$it]" } ?: "") + ")"
        }
        if (root.isJsonObject) {
            val obj = root.asJsonObject
            val topKeys = obj.keySet().joinToString(",")
            val arrayDescriptions = obj.entrySet().mapNotNull { (k, v) ->
                when {
                    v.isJsonArray -> {
                        val arr = v.asJsonArray
                        val sampleKeys = arr.firstOrNull()
                            ?.takeIf { it.isJsonObject }
                            ?.asJsonObject
                            ?.keySet()
                            ?.joinToString(",")
                        "$k[${arr.size()}]" + (sampleKeys?.let { "($it)" } ?: "")
                    }
                    else -> null
                }
            }.joinToString("; ")
            return "JsonObject(keys=[$topKeys]" +
                (if (arrayDescriptions.isNotEmpty()) ", arrays={$arrayDescriptions}" else "") + ")"
        }
        return "JsonPrimitive(${root.asJsonPrimitive})"
    }

    internal fun safeLong(obj: JsonObject, key: String): Long? = obj.get(key)?.asLongOrNull()
}
