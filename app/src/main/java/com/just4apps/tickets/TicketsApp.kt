package com.just4apps.tickets

import android.app.Application
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.Settings
import com.just4apps.tickets.notify.CheckWorker
import java.util.concurrent.ConcurrentHashMap

class TicketsApp : Application() {
    val settings by lazy { Settings(this) }

    /** The newest commit in which the user looked at each ticket, so the background check doesn't repeat it */
    val seenTickets = ConcurrentHashMap<String, String>()

    /** Only changed by the tests */
    var apiUrl = GitHubApi.DEFAULT_URL

    fun api(token: String) = GitHubApi(token, apiUrl)

    override fun onCreate() {
        super.onCreate()
        CheckWorker.createChannel(this)
    }
}
