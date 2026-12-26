package com.just4apps.tickets.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class NotifyPrefs(val assigned: Boolean, val changes: Boolean, val comments: Boolean, val newTickets: Boolean)

class Account(val url: String, val token: String, val login: String, val repo: Repo)

/** The one account of this installation, and the notification choices */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun account(): Account? {
        val token = prefs.getString("token", null)?.let(TokenCipher::decrypt) ?: return null
        fun text(name: String) = prefs.getString(name, null).orEmpty()
        return Account(
            text("url"), token, text("login"),
            Repo(text("owner"), text("repo"), text("branch"), canWrite = true, archived = false),
        )
    }

    fun saveAccount(account: Account) = prefs.edit {
        fun same(name: String, value: String) = prefs.getString(name, null).equals(value, ignoreCase = true)
        val onlyTokenChanged = same("owner", account.repo.owner) && same("repo", account.repo.name) && same("login", account.login)
        putString("url", account.url)
        putString("token", TokenCipher.encrypt(account.token))
        putString("login", account.login)
        putString("owner", account.repo.owner)
        putString("repo", account.repo.name)
        putString("branch", account.repo.branch)
        // after replacing an expired token, the user still hears about what happened in the meantime
        if (!onlyTokenChanged) remove("notifiedCommit")
        remove("tokenRejected")
    }

    var notify: NotifyPrefs
        get() = NotifyPrefs(
            prefs.getBoolean("notifyAssigned", true),
            prefs.getBoolean("notifyChanges", true),
            prefs.getBoolean("notifyComments", true),
            prefs.getBoolean("notifyNewTickets", false),
        )
        set(value) = prefs.edit {
            putBoolean("notifyAssigned", value.assigned)
            putBoolean("notifyChanges", value.changes)
            putBoolean("notifyComments", value.comments)
            putBoolean("notifyNewTickets", value.newTickets)
        }

    /** The newest commit the background check has looked at */
    var notifiedCommit: String?
        get() = prefs.getString("notifiedCommit", null)
        set(value) = prefs.edit { putString("notifiedCommit", value) }

    /** Whether the user was told that the background check can't sign in anymore */
    var tokenRejected: Boolean
        get() = prefs.getBoolean("tokenRejected", false)
        set(value) = prefs.edit { putBoolean("tokenRejected", value) }
}

/** Encrypts the token with a key that can't leave the device */
private object TokenCipher {
    private const val ALIAS = "token"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    /** Returns null if the key is gone, then the user has to enter the token again */
    fun decrypt(text: String): String? = runCatching {
        val bytes = Base64.getDecoder().decode(text)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }.getOrNull()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }
}
