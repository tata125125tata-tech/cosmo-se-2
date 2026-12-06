package com.example.repository

import com.example.model.Video
import com.example.model.VideoCategory
import com.example.network.VideoApiClient
import com.example.network.VideoApiJsonParser
import com.example.network.VideoApiLogger
import com.example.network.VideoApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

enum class VideoSortOrder(val apiValue: String) {
    RECENT("recent"),
    POPULAR("popular")
}

sealed class VideoResult<out T> {
    data class Success<T>(val data: T) : VideoResult<T>()
    data class Error(val message: String, val throwable: Throwable? = null) : VideoResult<Nothing>()
}

data class VideoFeedPage(
    val videos: List<Video>,
    val hasMore: Boolean,
    val rawCount: Int
)

object VideoContentSafetyFilter {

    enum class VideoContentStatus {
        GENERAL,
        AGE_RESTRICTED,
        EXCLUDED
    }

    enum class RejectionReason {
        ADULT_FLAG,
        VISIBILITY_OR_STATUS,
        BLOCKED_CATEGORY,
        RESTRICTED_KEYWORD,
        INVALID_OR_UNPLAYABLE
    }

    private val NON_ADULT_BLOCKED_STATUSES = setOf(
        "hidden",
        "inactive",
        "disabled",
        "deleted",
        "unavailable",
        "removed",
        "private",
        "blocked",
        "rejected"
    )

    private val ADULT_STATUSES = setOf(
        "adult",
        "nsfw",
        "age_restricted",
        "18+"
    )

    // Strict general-audience safety filter keywords (English + category/tag/localized explicit markers)
    private val RESTRICTED_KEYWORDS = listOf(
        "18+",
        "21+",
        "adult",
        "nsfw",
        "porn",
        "xxx",
        "erotic",
        "sex",
        "nude",
        "naked",
        "hentai",
        "uncensored",
        "onlyfans",
        "fetish",
        "incest",
        "inscet",
        "homemade",
        "solo",
        "milf",
        "escort",
        "camgirl",
        "stripper",
        "babies",
        "ကိုယ်တိုင်ရိုက်",
        "အမုန်းဆွဲ",
        "မောင်နှမ",
        "အင်းဆက်",
        "ဆယ်ကျော်သက်"
    )

    private val WORD_BOUNDARY_KEYWORDS = setOf(
        "sex",
        "xxx",
        "porn",
        "nude",
        "solo",
        "milf",
        "nsfw"
    )

    fun isCategoryVisibleInCatalog(category: VideoCategory): Boolean {
        if (category.id == VideoCategory.ALL_CATEGORY_ID) return true
        if (category.isHidden || !category.isActive) return false
        if (category.status != null && category.status in NON_ADULT_BLOCKED_STATUSES) return false
        return category.name.isNotBlank()
    }

    fun isCategorySafe(category: VideoCategory): Boolean {
        if (!isCategoryVisibleInCatalog(category)) return false
        if (category.isAdult) return false
        if (category.status != null && category.status in ADULT_STATUSES) return false
        return !containsRestrictedContent(category.name) && !containsRestrictedContent(category.slug.orEmpty())
    }

    fun filterSafeCategories(categories: List<VideoCategory>): List<VideoCategory> {
        return categories.filter { isCategorySafe(it) }
    }

    /**
     * Classifies a video for catalog display:
     * - EXCLUDED: hidden, inactive, unavailable, deleted, unplayable, or invalid record
     * - AGE_RESTRICTED: adult / age-restricted video (rendered with "Age Verify" badge; playback/download blocked)
     * - GENERAL: safe general-audience video (playable and downloadable when authorized)
     */
    fun classifyForCatalog(
        video: Video,
        knownCategoriesById: Map<Long, VideoCategory> = emptyMap(),
        hiddenCategoryIds: Set<Long> = emptySet(),
        adultCategoryIds: Set<Long> = emptySet()
    ): VideoContentStatus {
        if (video.isHidden || !video.isActive || !video.isAvailable) {
            return VideoContentStatus.EXCLUDED
        }
        if (video.status != null && video.status in NON_ADULT_BLOCKED_STATUSES) {
            return VideoContentStatus.EXCLUDED
        }
        if (video.id <= 0L || !video.isPlayable()) {
            return VideoContentStatus.EXCLUDED
        }
        if (video.categoryId in hiddenCategoryIds) {
            return VideoContentStatus.EXCLUDED
        }

        val matchedCategory = knownCategoriesById[video.categoryId]
        if (matchedCategory != null && !isCategoryVisibleInCatalog(matchedCategory)) {
            return VideoContentStatus.EXCLUDED
        }

        if (isRestrictedVideo(video, knownCategoriesById, adultCategoryIds)) {
            return VideoContentStatus.AGE_RESTRICTED
        }

        return VideoContentStatus.GENERAL
    }

    fun isRestrictedVideo(
        video: Video,
        knownCategoriesById: Map<Long, VideoCategory> = emptyMap(),
        adultCategoryIds: Set<Long> = emptySet()
    ): Boolean {
        if (video.requiresAgeVerification || video.isAdult) return true
        if (video.status != null && video.status in ADULT_STATUSES) return true
        if (video.categoryId in adultCategoryIds) return true

        val matchedCategory = knownCategoriesById[video.categoryId]
        if (matchedCategory != null && !isCategorySafe(matchedCategory)) return true

        if (containsRestrictedContent(video.categoryName)) return true
        if (containsRestrictedContent(video.tagsRaw)) return true
        if (containsRestrictedContent(video.title)) return true
        if (containsRestrictedContent(video.description)) return true

        return false
    }

    fun evaluateVideoSafety(
        video: Video,
        knownCategoriesById: Map<Long, VideoCategory> = emptyMap(),
        blockedCategoryIds: Set<Long> = emptySet()
    ): RejectionReason? {
        if (video.isAdult) return RejectionReason.ADULT_FLAG
        if (video.isHidden || !video.isActive || !video.isAvailable) return RejectionReason.VISIBILITY_OR_STATUS
        if (video.status != null &&
            (video.status in NON_ADULT_BLOCKED_STATUSES || video.status in ADULT_STATUSES)
        ) {
            return RejectionReason.VISIBILITY_OR_STATUS
        }
        if (video.id <= 0L || !video.hasValidTitle() || !video.isPlayable()) {
            return RejectionReason.INVALID_OR_UNPLAYABLE
        }
        if (video.categoryId in blockedCategoryIds) return RejectionReason.BLOCKED_CATEGORY

        val matchedCategory = knownCategoriesById[video.categoryId]
        if (matchedCategory != null && !isCategorySafe(matchedCategory)) {
            return RejectionReason.BLOCKED_CATEGORY
        }

        if (containsRestrictedContent(video.categoryName)) return RejectionReason.RESTRICTED_KEYWORD
        if (containsRestrictedContent(video.tagsRaw)) return RejectionReason.RESTRICTED_KEYWORD
        if (containsRestrictedContent(video.title)) return RejectionReason.RESTRICTED_KEYWORD
        if (containsRestrictedContent(video.description)) return RejectionReason.RESTRICTED_KEYWORD

        return null
    }

    fun isVideoSafe(
        video: Video,
        knownCategoriesById: Map<Long, VideoCategory> = emptyMap(),
        blockedCategoryIds: Set<Long> = emptySet()
    ): Boolean {
        return evaluateVideoSafety(video, knownCategoriesById, blockedCategoryIds) == null
    }

    fun filterSafeVideos(
        videos: List<Video>,
        allCategories: List<VideoCategory> = emptyList()
    ): List<Video> {
        val byId = allCategories.associateBy { it.id }
        val blockedIds = allCategories.filterNot { isCategorySafe(it) }.map { it.id }.toSet()
        return videos.filter { isVideoSafe(it, byId, blockedIds) }
    }

    internal fun containsRestrictedContent(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val lower = raw.lowercase(Locale.US)
        for (keyword in RESTRICTED_KEYWORDS) {
            if (keyword in WORD_BOUNDARY_KEYWORDS) {
                val regex = Regex("""(^|[^a-z0-9])${Regex.escape(keyword)}([^a-z0-9]|$)""")
                if (regex.containsMatchIn(lower)) return true
            } else {
                if (lower.contains(keyword)) return true
            }
        }
        return false
    }
}

class VideoRepository(
    private val apiService: VideoApiService = VideoApiClient.apiService
) {

    @Volatile
    private var cachedCategoriesById: Map<Long, VideoCategory> = emptyMap()

    @Volatile
    private var cachedSafeCategories: List<VideoCategory> = emptyList()

    @Volatile
    private var cachedHiddenCategoryIds: Set<Long> = emptySet()

    @Volatile
    private var cachedAdultCategoryIds: Set<Long> = emptySet()

    @Volatile
    private var cachedSafeVideos: List<Video> = emptyList()

    @Volatile
    private var cachedGeneralCatalogVideos: List<Video> = emptyList()

    suspend fun getSafeCategories(forceRefresh: Boolean = false): VideoResult<List<VideoCategory>> =
        withContext(Dispatchers.IO) {
            if (!forceRefresh && cachedCategoriesById.isNotEmpty()) {
                return@withContext VideoResult.Success(cachedSafeCategories)
            }
            try {
                val response = apiService.getCategories()
                val parsed = VideoApiJsonParser.parseCategories("api/categories", response)
                val inspection = parsed.inspection

                if (!inspection.isSuccessful) {
                    return@withContext VideoResult.Error(
                        inspection.apiErrorMessage ?: "HTTP ${inspection.httpCode} loading categories"
                    )
                }
                if (inspection.apiSuccessFlag == false) {
                    return@withContext VideoResult.Error(
                        inspection.apiErrorMessage ?: "Failed to load categories"
                    )
                }
                if (inspection.rootElement == null) {
                    return@withContext VideoResult.Error(
                        inspection.apiErrorMessage ?: "Malformed JSON loading categories"
                    )
                }

                val raw = parsed.dtos.map { it.toCategory() }
                val safe = VideoContentSafetyFilter.filterSafeCategories(raw)
                val hidden = raw.filterNot { VideoContentSafetyFilter.isCategoryVisibleInCatalog(it) }
                    .map { it.id }
                    .toSet()
                val adult = raw.filter {
                    VideoContentSafetyFilter.isCategoryVisibleInCatalog(it) &&
                        !VideoContentSafetyFilter.isCategorySafe(it)
                }.map { it.id }.toSet()

                cachedCategoriesById = raw.associateBy { it.id }
                cachedHiddenCategoryIds = hidden
                cachedAdultCategoryIds = adult
                cachedSafeCategories = safe

                VideoApiLogger.d(
                    "Categories summary: http=${inspection.httpCode} raw=${raw.size} " +
                        "parseErrors=${parsed.itemParseErrors} safe=${safe.size} " +
                        "ageRestricted=${adult.size} hidden=${hidden.size}"
                )
                VideoResult.Success(safe)
            } catch (e: Exception) {
                VideoApiLogger.e("Exception loading api/categories", e)
                VideoResult.Error(e.localizedMessage ?: "Network error loading categories", e)
            }
        }

    suspend fun getSafeTags(): List<String> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getTags()
            val parsed = VideoApiJsonParser.parseTags("api/tags", response)
            val inspection = parsed.inspection
            if (inspection.isSuccessful && inspection.apiSuccessFlag != false) {
                val apiTags = parsed.tags
                    .filter { it.isNotBlank() && !VideoContentSafetyFilter.containsRestrictedContent(it) }
                    .distinct()
                if (apiTags.isNotEmpty()) return@withContext apiTags
            } else {
                VideoApiLogger.d(
                    "api/tags unavailable (http=${inspection.httpCode}); falling back to safe video tags"
                )
            }
        } catch (e: Exception) {
            VideoApiLogger.w("Exception querying api/tags; falling back to safe video tags", e)
        }
        cachedSafeVideos
            .flatMap { it.tagList() }
            .filter { !VideoContentSafetyFilter.containsRestrictedContent(it) }
            .distinctBy { it.lowercase(Locale.US) }
    }

    /**
     * Fetches catalog videos (without category filter chips) classifying each active/playable video
     * into general-audience vs age-restricted ("Age Verify") while preserving strict playback/download isolation.
     */
    suspend fun getCatalogVideos(
        searchQuery: String? = null,
        sortOrder: VideoSortOrder = VideoSortOrder.RECENT,
        page: Int = 1,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        forceRefreshCategories: Boolean = false
    ): VideoResult<VideoFeedPage> = withContext(Dispatchers.IO) {
        if (forceRefreshCategories || cachedCategoriesById.isEmpty()) {
            getSafeCategories(forceRefresh = forceRefreshCategories)
        }

        val normalizedQuery = searchQuery?.trim()?.takeIf { it.isNotBlank() }

        try {
            val response = apiService.getVideos(
                categoryId = null,
                search = normalizedQuery,
                sort = sortOrder.apiValue,
                page = page,
                limit = pageSize
            )
            val parsed = VideoApiJsonParser.parseVideos("api/videos", response)
            val inspection = parsed.inspection

            if (!inspection.isSuccessful) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "HTTP ${inspection.httpCode} loading videos"
                )
            }
            if (inspection.apiSuccessFlag == false) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "Failed to load videos"
                )
            }
            if (inspection.rootElement == null) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "Malformed JSON loading videos"
                )
            }

            val rawDtos = parsed.dtos
            val domainVideos = rawDtos.map { it.toVideo(VideoApiClient.BASE_URL) }

            var generalCount = 0
            var ageVerifyCount = 0
            var excludedCount = 0

            val catalogVideos = ArrayList<Video>(domainVideos.size)
            val safePool = ArrayList<Video>(domainVideos.size)

            for (video in domainVideos) {
                when (
                    VideoContentSafetyFilter.classifyForCatalog(
                        video = video,
                        knownCategoriesById = cachedCategoriesById,
                        hiddenCategoryIds = cachedHiddenCategoryIds,
                        adultCategoryIds = cachedAdultCategoryIds
                    )
                ) {
                    VideoContentSafetyFilter.VideoContentStatus.GENERAL -> {
                        val clean = video.copy(requiresAgeVerification = false)
                        catalogVideos.add(clean)
                        if (clean.hasValidTitle()) {
                            safePool.add(clean)
                        }
                        generalCount++
                    }
                    VideoContentSafetyFilter.VideoContentStatus.AGE_RESTRICTED -> {
                        val gated = video.copy(
                            requiresAgeVerification = true
                        )
                        catalogVideos.add(gated)
                        ageVerifyCount++
                    }
                    VideoContentSafetyFilter.VideoContentStatus.EXCLUDED -> {
                        excludedCount++
                    }
                }
            }

            VideoApiLogger.d(
                "Catalog pipeline summary: http=${inspection.httpCode} raw=${rawDtos.size} " +
                    "parseErrors=${parsed.itemParseErrors} general=$generalCount " +
                    "ageVerify=$ageVerifyCount excluded=$excludedCount"
            )

            val filteredLocally = applyTitleSearchAndSort(
                videos = catalogVideos,
                searchQuery = normalizedQuery,
                sortOrder = sortOrder
            )

            if (page == 1 && normalizedQuery == null) {
                cachedSafeVideos = safePool
                cachedGeneralCatalogVideos = catalogVideos
                    .filter { !it.requiresAgeVerification }
                    .distinctBy { it.id }
            }

            val hasMore = when {
                inspection.hasMore != null -> inspection.hasMore
                rawDtos.size < pageSize -> false
                else -> page == 1 && rawDtos.size >= pageSize
            }

            VideoResult.Success(
                VideoFeedPage(
                    videos = filteredLocally,
                    hasMore = hasMore,
                    rawCount = rawDtos.size
                )
            )
        } catch (e: Exception) {
            VideoApiLogger.e("Exception loading api/videos", e)
            VideoResult.Error(e.localizedMessage ?: "Network error loading videos", e)
        }
    }

    suspend fun getSafeVideos(
        categoryId: Long? = null,
        searchQuery: String? = null,
        sortOrder: VideoSortOrder = VideoSortOrder.RECENT,
        page: Int = 1,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        forceRefreshCategories: Boolean = false
    ): VideoResult<VideoFeedPage> = withContext(Dispatchers.IO) {
        if (forceRefreshCategories || cachedCategoriesById.isEmpty()) {
            getSafeCategories(forceRefresh = forceRefreshCategories)
        }

        val normalizedCategoryId = categoryId?.takeIf { it > 0L }
        val normalizedQuery = searchQuery?.trim()?.takeIf { it.isNotBlank() }

        try {
            val response = apiService.getVideos(
                categoryId = normalizedCategoryId,
                search = normalizedQuery,
                sort = sortOrder.apiValue,
                page = page,
                limit = pageSize
            )
            val parsed = VideoApiJsonParser.parseVideos("api/videos", response)
            val inspection = parsed.inspection

            if (!inspection.isSuccessful) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "HTTP ${inspection.httpCode} loading videos"
                )
            }
            if (inspection.apiSuccessFlag == false) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "Failed to load videos"
                )
            }
            if (inspection.rootElement == null) {
                return@withContext VideoResult.Error(
                    inspection.apiErrorMessage ?: "Malformed JSON loading videos"
                )
            }

            val rawDtos = parsed.dtos
            val domainVideos = rawDtos.map { it.toVideo(VideoApiClient.BASE_URL) }
            val blockedIds = cachedHiddenCategoryIds + cachedAdultCategoryIds

            val safeVideos = domainVideos.filter { video ->
                VideoContentSafetyFilter.isVideoSafe(
                    video = video,
                    knownCategoriesById = cachedCategoriesById,
                    blockedCategoryIds = blockedIds
                )
            }

            val filteredLocally = applyLocalFilterAndSort(
                videos = safeVideos,
                categoryId = normalizedCategoryId,
                searchQuery = normalizedQuery,
                sortOrder = sortOrder
            )

            if (page == 1 && normalizedCategoryId == null && normalizedQuery == null) {
                cachedSafeVideos = filteredLocally
            }

            val hasMore = when {
                inspection.hasMore != null -> inspection.hasMore
                rawDtos.size < pageSize -> false
                else -> page == 1 && rawDtos.size >= pageSize
            }

            VideoResult.Success(
                VideoFeedPage(
                    videos = filteredLocally,
                    hasMore = hasMore,
                    rawCount = rawDtos.size
                )
            )
        } catch (e: Exception) {
            VideoApiLogger.e("Exception loading api/videos", e)
            VideoResult.Error(e.localizedMessage ?: "Network error loading videos", e)
        }
    }

    suspend fun getRelatedVideos(currentVideo: Video, limit: Int = 10): List<Video> =
        withContext(Dispatchers.IO) {
            if (cachedGeneralCatalogVideos.isEmpty() && cachedSafeVideos.isEmpty()) {
                getCatalogVideos(page = 1, pageSize = 40)
            }
            val adultBlockedIds = cachedHiddenCategoryIds + cachedAdultCategoryIds
            val pool = (cachedGeneralCatalogVideos + cachedSafeVideos)
                .distinctBy { it.id }
                .filter { candidate ->
                    candidate.id != currentVideo.id &&
                        !candidate.requiresAgeVerification &&
                        !VideoContentSafetyFilter.isRestrictedVideo(
                            candidate,
                            cachedCategoriesById,
                            cachedAdultCategoryIds
                        ) &&
                        VideoContentSafetyFilter.classifyForCatalog(
                            candidate,
                            knownCategoriesById = cachedCategoriesById,
                            hiddenCategoryIds = cachedHiddenCategoryIds,
                            adultCategoryIds = adultBlockedIds
                        ) == VideoContentSafetyFilter.VideoContentStatus.GENERAL
                }
            val currentTags = currentVideo.tagList().map { it.lowercase(Locale.US) }.toSet()

            pool.sortedWith(
                compareByDescending<Video> {
                    if (it.categoryId == currentVideo.categoryId && currentVideo.categoryId > 0L) 2 else 0
                }.thenByDescending { candidate ->
                    candidate.tagList().count { it.lowercase(Locale.US) in currentTags }
                }.thenByDescending { it.views }
            ).take(limit)
        }

    suspend fun recordVideoView(videoId: Long): Long? = withContext(Dispatchers.IO) {
        if (videoId <= 0L) return@withContext null
        runCatching {
            val endpoint = "api/videos/$videoId/view"
            val response = apiService.recordView(videoId)
            val body = VideoApiJsonParser.parseActionResponse(endpoint, response)
            if (response.isSuccessful && body?.success != false) {
                body?.views ?: body?.video?.views?.let { elem ->
                    runCatching { elem.asJsonPrimitive.asLong }.getOrNull()
                }
            } else {
                null
            }
        }.onFailure { err ->
            VideoApiLogger.w("Failed recording view for videoId=$videoId", err)
        }.getOrNull()
    }

    suspend fun likeVideo(videoId: Long): Long? = withContext(Dispatchers.IO) {
        if (videoId <= 0L) return@withContext null
        runCatching {
            val endpoint = "api/videos/$videoId/like"
            val response = apiService.likeVideo(videoId)
            val body = VideoApiJsonParser.parseActionResponse(endpoint, response)
            if (response.isSuccessful && body?.success != false) {
                body?.likes ?: body?.video?.likes?.let { elem ->
                    runCatching { elem.asJsonPrimitive.asLong }.getOrNull()
                }
            } else {
                null
            }
        }.onFailure { err ->
            VideoApiLogger.w("Failed liking videoId=$videoId", err)
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 20

        @Volatile
        private var instance: VideoRepository? = null

        fun getInstance(): VideoRepository {
            return instance ?: synchronized(this) {
                instance ?: VideoRepository().also { instance = it }
            }
        }

        internal fun applyTitleSearchAndSort(
            videos: List<Video>,
            searchQuery: String?,
            sortOrder: VideoSortOrder
        ): List<Video> {
            val filtered = if (searchQuery.isNullOrBlank()) {
                videos
            } else {
                val q = searchQuery.trim().lowercase(Locale.US)
                videos.filter { video ->
                    video.hasValidTitle() && video.title.lowercase(Locale.US).contains(q)
                }
            }
            return sortVideos(filtered, sortOrder)
        }

        internal fun applyLocalFilterAndSort(
            videos: List<Video>,
            categoryId: Long?,
            searchQuery: String?,
            sortOrder: VideoSortOrder
        ): List<Video> {
            val filtered = videos.filter { video ->
                val matchesCategory = categoryId == null || categoryId <= 0L || video.categoryId == categoryId
                val matchesSearch = if (searchQuery.isNullOrBlank()) {
                    true
                } else {
                    val q = searchQuery.trim().lowercase(Locale.US)
                    video.hasValidTitle() && video.title.lowercase(Locale.US).contains(q)
                }
                matchesCategory && matchesSearch
            }
            return sortVideos(filtered, sortOrder)
        }

        private fun sortVideos(videos: List<Video>, sortOrder: VideoSortOrder): List<Video> {
            return when (sortOrder) {
                VideoSortOrder.RECENT -> videos.sortedWith(
                    compareByDescending<Video> { it.createdAtEpochMillis() }
                        .thenByDescending { it.id }
                )
                VideoSortOrder.POPULAR -> videos.sortedWith(
                    compareByDescending<Video> { it.views }
                        .thenByDescending { it.likes }
                        .thenByDescending { it.createdAtEpochMillis() }
                )
            }
        }
    }
}
