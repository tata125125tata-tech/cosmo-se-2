package com.example.network

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Headers

interface ComicApiService {
    @GET("api/comics")
    @Headers("Accept: application/json")
    suspend fun getComics(): Response<ResponseBody>
}
