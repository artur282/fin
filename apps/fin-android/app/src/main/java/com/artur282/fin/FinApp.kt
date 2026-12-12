package com.artur282.fin

import android.app.Application
import android.content.Context
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.TokenStore

/**
 * Hand-rolled composition root. A scaffold this small does not justify a DI
 * framework: the container is created once and read from the activity.
 */
class AppContainer(context: Context) {
    val tokenStore: TokenStore = TokenStore(context)
    val api: FinApiClient = FinApiClient(tokenStore)
    val session: SessionRepository = SessionRepository(tokenStore, api)
}

class FinApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
