package com.example.network

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object VideoApiClient {

    const val BASE_URL = "https://square-firefly-1b55.mb125mb.workers.dev/"

    init {
        require(BASE_URL.endsWith("/")) {
            "VideoApiClient BASE_URL must end with '/': $BASE_URL"
        }
    }

    private val diagnosticsInterceptor = Interceptor { chain ->
        val request = chain.request()
        val startNs = System.nanoTime()
        VideoApiLogger.d("HTTP -> ${request.method} ${request.url}")
        try {
            val response = chain.proceed(request)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            val contentType = response.header("Content-Type").orEmpty()
            val contentLength = response.header("Content-Length") ?: "unknown"
            VideoApiLogger.d(
                "HTTP <- ${response.code} ${response.message} (${elapsedMs}ms) " +
                    "url=${response.request.url} contentType=$contentType contentLength=$contentLength"
            )
            response
        } catch (t: Throwable) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            VideoApiLogger.e("HTTP !! failed (${elapsedMs}ms) url=${request.url}", t)
            throw t
        }
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(diagnosticsInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val retrofit: Retrofit by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    val apiService: VideoApiService by lazy {
        retrofit.create(VideoApiService::class.java)
    }
}
