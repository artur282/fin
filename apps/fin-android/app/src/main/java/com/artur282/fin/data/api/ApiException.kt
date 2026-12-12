package com.artur282.fin.data.api

/** A typed failure from the Fin API or from the transport underneath it. */
class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
    val requestId: String? = null,
) : Exception(message) {

    val isOffline: Boolean get() = status == 0

    val isUnauthorized: Boolean get() = status == 401

    companion object {
        fun offline(): ApiException = ApiException(
            status = 0,
            code = "network_error",
            message = "Cannot reach the API. Check the base URL and that the server is running.",
        )
    }
}
