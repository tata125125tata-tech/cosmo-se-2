package com.example.network

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit

object ComicApiClient {

    const val BASE_URL = "https://snowy-moon-c18b.mayy125mayy.workers.dev/"

    init {
        require(BASE_URL.endsWith("/")) {
            "ComicApiClient BASE_URL must end with '/': $BASE_URL"
        }
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val retrofit: Retrofit by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .build()
    }

    val apiService: ComicApiService by lazy {
        retrofit.create(ComicApiService::class.java)
    }
}
