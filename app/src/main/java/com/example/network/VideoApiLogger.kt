package com.example.network

import android.util.Log

/**
 * Lightweight logger for Cosmo Videos API diagnostics that works safely in both
 * Android runtime and plain JVM unit tests.
 */
object VideoApiLogger {
    private const val TAG = "CosmoVideoApi"

    @Volatile
    var testListener: ((level: String, message: String) -> Unit)? = null

    fun d(message: String) {
        testListener?.invoke("D", message)
        runCatching { Log.d(TAG, message) }
    }

    fun w(message: String, throwable: Throwable? = null) {
        testListener?.invoke("W", if (throwable != null) "$message (${throwable.message})" else message)
        runCatching {
            if (throwable != null) Log.w(TAG, message, throwable) else Log.w(TAG, message)
        }
    }

    fun e(message: String, throwable: Throwable? = null) {
        testListener?.invoke("E", if (throwable != null) "$message (${throwable.message})" else message)
        runCatching {
            if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        }
    }
}
