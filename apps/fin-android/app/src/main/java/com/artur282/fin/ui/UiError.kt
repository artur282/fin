package com.artur282.fin.ui

import com.artur282.fin.data.api.ApiException

/** Message and request id to render for any failure. */
data class UiError(val message: String, val requestId: String? = null)

fun describeFailure(error: Throwable): UiError = when (error) {
    is ApiException -> UiError(error.message, error.requestId)
    else -> UiError(error.message ?: "Something went wrong.")
}
