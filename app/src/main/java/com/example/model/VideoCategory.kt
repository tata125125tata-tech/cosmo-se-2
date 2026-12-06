package com.example.model

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import java.io.Serializable
import java.util.Locale

data class VideoCategoriesResponse(
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("categories") val categories: List<VideoCategoryDto>? = null,
    @SerializedName("data") val data: List<VideoCategoryDto>? = null,
    @SerializedName("error") val error: String? = null
)

data class VideoCategoryDto(
    @SerializedName("id") val id: JsonElement? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("video_count") val videoCount: JsonElement? = null,
    @SerializedName("is_adult") val isAdult: JsonElement? = null,
    @SerializedName("adult") val adult: JsonElement? = null,
    @SerializedName("nsfw") val nsfw: JsonElement? = null,
    @SerializedName("age_restricted") val ageRestricted: JsonElement? = null,
    @SerializedName("is_hidden") val isHidden: JsonElement? = null,
    @SerializedName("hidden") val hidden: JsonElement? = null,
    @SerializedName("is_active") val isActive: JsonElement? = null,
    @SerializedName("active") val active: JsonElement? = null,
    @SerializedName("status") val status: String? = null
) {
    fun toCategory(): VideoCategory {
        val resolvedId = id.asLongOrNull() ?: 0L
        val resolvedCount = videoCount.asLongOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
        val adultFlag = (isAdult.asBooleanOrNull() == true) ||
            (adult.asBooleanOrNull() == true) ||
            (nsfw.asBooleanOrNull() == true) ||
            (ageRestricted.asBooleanOrNull() == true)
        val hiddenFlag = (isHidden.asBooleanOrNull() == true) ||
            (hidden.asBooleanOrNull() == true)
        val activeFlag = (isActive.asBooleanOrNull() ?: active.asBooleanOrNull()) ?: true
        return VideoCategory(
            id = resolvedId,
            name = name?.trim().orEmpty(),
            slug = slug?.trim()?.lowercase(Locale.US),
            videoCount = resolvedCount,
            isAdult = adultFlag,
            isHidden = hiddenFlag,
            isActive = activeFlag,
            status = status?.trim()?.lowercase(Locale.US)
        )
    }
}

data class VideoCategory(
    val id: Long,
    val name: String,
    val slug: String? = null,
    val videoCount: Int = 0,
    val isAdult: Boolean = false,
    val isHidden: Boolean = false,
    val isActive: Boolean = true,
    val status: String? = null
) : Serializable {
    companion object {
        const val ALL_CATEGORY_ID = 0L

        fun allCategory(label: String): VideoCategory {
            return VideoCategory(
                id = ALL_CATEGORY_ID,
                name = label,
                isAdult = false,
                isHidden = false,
                isActive = true
            )
        }
    }
}
