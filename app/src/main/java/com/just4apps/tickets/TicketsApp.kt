package com.just4apps.tickets

import android.app.Application
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitHubApi

class TicketsApp : Application() {
    val storage by lazy { KeyValueBl(this) }

    /** Only changed by the tests */
    var apiUrl = GitHubApi.DEFAULT_URL

    var gitUrl = GitClient.DEFAULT_URL

    /** How often the app asks GitHub for the user's access while it's open, in milliseconds. Also only changed by the tests. */
    var accessCheckInterval = 10 * 60_000L

    fun git(token: String) = GitClient(token, gitUrl)
    fun api(token: String) = GitHubApi(token, apiUrl)

    override fun onCreate() {
        super.onCreate()
        // the first version kept its account there
        deleteSharedPreferences("settings")
    }
}
