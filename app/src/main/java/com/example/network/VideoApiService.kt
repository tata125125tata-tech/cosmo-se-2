package com.example.network

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface VideoApiService {

    @GET("api/videos")
    suspend fun getVideos(
        @Query("category_id") categoryId: Long? = null,
        @Query("search") search: String? = null,
        @Query("sort") sort: String? = null,
        @Query("page") page: Int? = null,
        @Query("limit") limit: Int? = null
    ): Response<ResponseBody>

    @GET("api/categories")
    suspend fun getCategories(): Response<ResponseBody>

    @GET("api/tags")
    suspend fun getTags(): Response<ResponseBody>

    @POST("api/videos/{id}/view")
    suspend fun recordView(@Path("id") videoId: Long): Response<ResponseBody>

    @POST("api/videos/{id}/like")
    suspend fun likeVideo(@Path("id") videoId: Long): Response<ResponseBody>
}
