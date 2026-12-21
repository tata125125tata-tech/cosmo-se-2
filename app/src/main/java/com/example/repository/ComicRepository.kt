package com.example.repository

import com.example.model.Comic
import com.example.network.ComicApiClient
import com.example.network.ComicApiJsonParser
import com.example.network.ComicApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

sealed class ComicResult<out T> {
    data class Success<out T>(val data: T) : ComicResult<T>()
    data class Error(val message: String, val cause: Throwable? = null) : ComicResult<Nothing>()
}

class ComicRepository(
    private val fetcher: suspend () -> List<Comic> = defaultFetcher(ComicApiClient.apiService)
) {
    private val cacheMutex = Mutex()
    @Volatile
    private var cached: List<Comic>? = null

    suspend fun fetchComics(forceRefresh: Boolean = false): ComicResult<List<Comic>> =
        withContext(Dispatchers.IO) {
            cacheMutex.withLock {
                if (!forceRefresh) {
                    cached?.let { return@withContext ComicResult.Success(it) }
                }
                try {
                    val comics = fetcher()
                    cached = comics
                    ComicResult.Success(comics)
                } catch (t: Throwable) {
                    // Match JS behavior: clear cached promise/value on failure
                    cached = null
                    ComicResult.Error(mapErrorMessage(t), t)
                }
            }
        }

    fun clearCache() {
        cached = null
    }

    fun filterAndSearch(comics: List<Comic>, query: String): List<Comic> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return comics
        return comics.filter { comic ->
            comic.title.lowercase().contains(needle) ||
                comic.tags.any { tag -> tag.lowercase().contains(needle) }
        }
    }

    private fun mapErrorMessage(t: Throwable): String {
        return when (t) {
            is UnknownHostException -> "No internet connection. Please check your network and retry."
            is SocketTimeoutException -> "The comic catalog took too long to respond. Please retry."
            is IOException -> "Network error while loading comics. Please try again."
            is IllegalStateException -> t.message?.takeIf { it.isNotBlank() } ?: "Unexpected response"
            else -> t.message?.takeIf { it.isNotBlank() } ?: "Request failed"
        }
    }

    companion object {
        @Volatile
        private var instance: ComicRepository? = null

        fun getInstance(): ComicRepository {
            return instance ?: synchronized(this) {
                instance ?: ComicRepository().also { instance = it }
            }
        }

        private fun defaultFetcher(service: ComicApiService): suspend () -> List<Comic> = {
            val response = service.getComics()
            if (!response.isSuccessful) {
                throw IllegalStateException("Request failed (${response.code()})")
            }
            val body = response.body()?.use { it.string() }
                ?: throw IllegalStateException("Unexpected response")
            ComicApiJsonParser.parseComicsArray(body)
        }
    }
}
