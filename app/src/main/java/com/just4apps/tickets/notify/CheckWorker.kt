package com.just4apps.tickets.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.just4apps.tickets.MainActivity
import com.just4apps.tickets.R
import com.just4apps.tickets.TicketsApp
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.model.parseDoc
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Looks for changes by other users while the app is closed */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        check()
        (applicationContext as TicketsApp).settings.tokenRejected = false
        Result.success()
    } catch (_: IOException) {
        Result.success() // the next check picks up from the same commit
    } catch (e: ApiException) {
        val settings = (applicationContext as TicketsApp).settings
        // tell the user once, otherwise the silence looks like nothing happened
        if (e.code == 401 && !settings.tokenRejected) settings.tokenRejected = showTokenRejected(applicationContext)
        Result.success()
    }

    private suspend fun check() {
        val app = applicationContext as TicketsApp
        val account = app.settings.account() ?: return
        val api = app.api(account.token)
        val repo = account.repo
        val head = api.head(repo) ?: return
        val from = app.settings.notifiedCommit
        if (from == head) return
        val commits = from?.let { api.commitsSince(repo, it, head) }.orEmpty()
        val prefs = app.settings.notify

        val files = mutableMapOf<String, Map<String, String>>()
        val docs = mutableMapOf<String, JsonObject?>()
        suspend fun filesOf(commit: String) = files.getOrPut(commit) { api.files(repo, commit) }

        val order = commits.withIndex().associate { (index, commit) -> commit.sha to index }
        for (commit in commits) {
            if (commit.login.equals(account.login, ignoreCase = true)) continue
            val parent = commit.parent ?: continue
            Events.of(filesOf(parent), filesOf(commit.sha), commit.login ?: commit.authorName, account.login, prefs) { sha ->
                docs.getOrPut(sha) { runCatching { parseDoc(api.blob(repo, sha)) }.getOrElse { if (it is IllegalArgumentException) null else throw it } }
            }.filter { event ->
                // skip what the user already saw on the ticket's screen
                val seen = app.seenTickets[event.ticket]?.let(order::get)
                seen == null || seen < order.getValue(commit.sha)
            }.forEach { show(applicationContext, it) }
            // a failure further on must not repeat these notifications
            app.settings.notifiedCommit = commit.sha
        }
        // GitHub returns a limited number of commits at once, the next check continues after the last one
        if (commits.size < MAX_COMMITS) app.settings.notifiedCommit = head
        else app.settings.notifiedCommit = commits.last().sha
    }

    companion object {
        const val EXTRA_TICKET = "ticket"
        const val EXTRA_SETTINGS = "settings"
        private const val CHANNEL = "tickets"
        private const val MAX_COMMITS = 100

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.notify_channel), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

        private fun show(context: Context, event: Event) {
            val text = when (event.kind) {
                EventKind.ASSIGNED -> R.string.notify_assigned
                EventKind.CHANGED -> R.string.notify_changed
                EventKind.COMMENTED -> R.string.notify_commented
                EventKind.CREATED -> R.string.notify_created
            }
            // a newer event of the same kind replaces the older one of the same ticket
            notify(context, "${event.kind} ${event.ticket}".hashCode(), "${event.ticket}: ${event.title}", context.getString(text, event.author)) {
                putExtra(EXTRA_TICKET, event.ticket)
            }
        }

        private fun showTokenRejected(context: Context): Boolean =
            notify(context, "token".hashCode(), context.getString(R.string.app_name), context.getString(R.string.error_token_rejected)) {
                putExtra(EXTRA_SETTINGS, true)
            }

        /** Returns false if the user doesn't allow notifications */
        private fun notify(context: Context, id: Int, title: String, text: String, extras: Intent.() -> Unit): Boolean {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return false
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply(extras)
            val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            NotificationManagerCompat.from(context).notify(
                id,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
            return true
        }
    }
}
