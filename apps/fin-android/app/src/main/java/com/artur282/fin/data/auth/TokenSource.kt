package com.artur282.fin.data.auth

/**
 * The token operations the API client needs. [TokenStore] is the encrypted
 * Android implementation; tests supply a plain fake.
 */
interface TokenSource {
    fun baseUrl(): String
    fun accessToken(): String?
    fun refreshToken(): String?
    fun saveTokens(accessToken: String, refreshToken: String)
}
