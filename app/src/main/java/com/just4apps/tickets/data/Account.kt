package com.just4apps.tickets.data

/** [url] is the address of the settings repository, as the user entered it */
data class Account(val url: String, val token: String, val user: Author, val settings: Repo, val tickets: Repo) {
    val login get() = user.login
    val isAdmin get() = settings.canWrite
}
