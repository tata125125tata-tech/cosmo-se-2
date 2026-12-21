package com.example.model

import java.io.Serializable

data class ComicChapter(
    val name: String,
    val images: List<String>
) : Serializable {
    val pageCount: Int
        get() = images.size
}

data class Comic(
    val id: Long,
    val title: String,
    val coverUrl: String,
    val tags: List<String>,
    val chapters: List<ComicChapter>,
    val createdAt: Long
) : Serializable {
    val chapterCount: Int
        get() = chapters.size

    val totalPageCount: Int
        get() = chapters.sumOf { it.images.size }
}

object XvcomicUtils {
    private val FILE_TYPE_REGEX = Regex("\\.(pdf|zip|rar|cbz|cbr|7z)$", RegexOption.IGNORE_CASE)

    /**
     * Port of JS `fileType(url)`: strips query/fragment and returns uppercase archive/doc extension
     * or "File" if none matches.
     */
    fun fileType(url: String?): String {
        val base = url.orEmpty().split('?', '#').firstOrNull().orEmpty()
        val match = FILE_TYPE_REGEX.find(base)
        return match?.groupValues?.getOrNull(1)?.uppercase() ?: "File"
    }
}
