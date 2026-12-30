package com.just4apps.tickets

import android.content.Context
import com.just4apps.tickets.data.Account
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.data.TokenCipher
import com.just4apps.tickets.repo.Draft
import com.just4apps.tickets.shared.database.KeyValueDal
import org.json.JSONObject

/** Everything the app stores on the device. Use only one, because changes to the drafts wait for each other. */
class KeyValueBl(context: Context) {
    private val keyValueDal: KeyValueDal = KeyValueDal(context)

    companion object {
        const val DEFAULT_SECONDS_BETWEEN_CHECKS = 60
        const val MIN_SECONDS_BETWEEN_CHECKS = 60
        const val SECONDS_BETWEEN_CHECKS_KEY = "secondsBetweenChecksInt"
        const val ACCOUNT_KEY = "accountObj"

        // followed by the ID of the settings repository and the user
        const val DRAFTS_KEY = "draftsString"
    }

    // The account

    /**
     * Null if there is none, or only one from before there were two repositories. The token is empty if the device can't
     * decrypt it anymore, then the user has to enter it again.
     */
    fun getAccount(): Account? {
        val json = keyValueDal.getJsonObj(ACCOUNT_KEY) ?: return null
        return Account(
            json.getString("url"), TokenCipher.decrypt(json.getString("token")).orEmpty(), Author(json.getString("login"), json.optLong("userId")),
            json.optJSONObject("settings")?.toRepo() ?: return null, json.optJSONObject("tickets")?.toRepo() ?: return null,
        )
    }

    fun setAccount(account: Account) {
        // one value, so the token never belongs to another repository
        keyValueDal.upsertJsonObj(
            ACCOUNT_KEY,
            JSONObject()
                .put("url", account.url)
                .put("token", TokenCipher.encrypt(account.token))
                .put("login", account.login)
                .put("userId", account.user.id)
                .put("settings", account.settings.toJson())
                .put("tickets", account.tickets.toJson()),
        )
        moveDrafts(account)
    }

    private fun Repo.toJson() = JSONObject()
        .put("owner", owner).put("name", name).put("branch", branch).put("canWrite", canWrite).put("public", isPublic).put("id", id)

    private fun JSONObject.toRepo() =
        Repo(
            getString("owner"), getString("name"), getString("branch"), getBoolean("canWrite"), archived = false, isPublic = getBoolean("public"),
            id = optLong("id"),
        )

    // Settings

    fun getSecondsBetweenChecks(): Int = keyValueDal
        .getIntOrDefault(SECONDS_BETWEEN_CHECKS_KEY, DEFAULT_SECONDS_BETWEEN_CHECKS)
        .coerceAtLeast(MIN_SECONDS_BETWEEN_CHECKS)

    fun setSecondsBetweenChecks(seconds: Int): Long = keyValueDal.upsertInt(SECONDS_BETWEEN_CHECKS_KEY, seconds)

    // Unsaved drafts. They belong to a settings repository and a user, and are kept while another one is connected.

    /** The one that was changed last comes last */
    @Synchronized
    fun getDrafts(account: Account): List<Draft> = Draft.listFromText(keyValueDal.getStringOrDefault(draftsKey(account), "[]"))

    /** Adds the draft, or replaces its earlier state */
    @Synchronized
    fun putDraft(account: Account, draft: Draft) = setDrafts(account, getDrafts(account).filter { it.key != draft.key } + draft)

    /** After it was saved or discarded */
    @Synchronized
    fun removeDraft(account: Account, key: String) = setDrafts(account, getDrafts(account).filter { it.key != key })

    private fun setDrafts(account: Account, drafts: List<Draft>) {
        if (drafts.isEmpty()) keyValueDal.delete(draftsKey(account))
        else keyValueDal.upsertString(draftsKey(account), Draft.listToText(drafts))
    }

    /** The ID stays the same when the repository is renamed */
    private fun draftsKey(account: Account) =
        if (account.settings.id == 0L) oldDraftsKey(account) else "$DRAFTS_KEY/${account.settings.id}/${account.login}".lowercase()

    /** From before the ID was stored. GitHub doesn't distinguish upper and lower case in names. */
    private fun oldDraftsKey(account: Account) =
        "$DRAFTS_KEY/${account.settings.fullName}/${account.login}".lowercase()

    @Synchronized
    private fun moveDrafts(account: Account) {
        val old = oldDraftsKey(account)
        if (draftsKey(account) == old) return
        val drafts = Draft.listFromText(keyValueDal.getStringOrDefault(old, "[]")).ifEmpty { return }
        val newer = getDrafts(account)
        setDrafts(account, drafts.filter { draft -> newer.none { it.key == draft.key } } + newer)
        keyValueDal.delete(old)
    }
}
