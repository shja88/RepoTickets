package com.just4apps.tickets

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.just4apps.tickets.data.Account
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.repo.Draft
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.shared.database.KeyValueDal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class KeyValueBlTest {

    // uses its own database file, to leave the app's settings alone
    private class TestContext(base: Context) : ContextWrapper(base) {
        override fun getDatabasePath(name: String): File = super.getDatabasePath("test_bl_$name")

        override fun openOrCreateDatabase(
            name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?
        ): SQLiteDatabase {
            val file = getDatabasePath(name)
            file.parentFile?.mkdirs()
            return SQLiteDatabase.openOrCreateDatabase(file.path, factory, errorHandler)
        }
    }

    private lateinit var context: Context
    private lateinit var bl: KeyValueBl

    @Before
    fun setUp() {
        context = TestContext(InstrumentationRegistry.getInstrumentation().targetContext)
        SQLiteDatabase.deleteDatabase(context.getDatabasePath("app_database.db"))
        bl = KeyValueBl(context)
    }

    private fun account(login: String = "alice", repo: String = "work", token: String = "secret-token", id: Long = 5) =
        Account(
            "https://github.com/alice/$repo", token, Author(login, 7),
            Repo("alice", repo, "main", canWrite = false, archived = false, isPublic = true, id = id), Repo("alice", "$repo-tickets", "main", canWrite = true, archived = false),
        )

    @Test
    fun defaults() {
        assertNull(bl.getAccount())
        assertEquals(60, bl.getSecondsBetweenChecks())
        assertEquals(emptyList<Draft>(), bl.getDrafts(account()))
    }

    @Test
    fun settings_areKept() {
        bl.setSecondsBetweenChecks(90)
        val reopened = KeyValueBl(context)
        assertEquals(90, reopened.getSecondsBetweenChecks())

        bl.setSecondsBetweenChecks(1)
        assertEquals(60, bl.getSecondsBetweenChecks())
    }

    @Test
    fun token_isStoredEncrypted() {
        bl.setAccount(account())
        val stored = KeyValueBl(context).getAccount()!!
        assertEquals("secret-token", stored.token)
        assertEquals(account(), stored)

        val dal = KeyValueDal(context)
        val json = dal.getJsonObj(KeyValueBl.ACCOUNT_KEY)!!
        assertFalse("secret-token" in json.toString())

        // the key is gone, for example after a reset of the screen lock
        dal.upsertJsonObj(KeyValueBl.ACCOUNT_KEY, json.put("token", "AAAA"))
        assertEquals("" to "work", bl.getAccount()!!.let { it.token to it.settings.name })

        // from before there were two repositories
        dal.upsertJsonObj(KeyValueBl.ACCOUNT_KEY, json.apply { remove("tickets") })
        assertNull(bl.getAccount())
    }

    @Test
    fun drafts_areOrderedByTheLastChange() {
        fun draft(id: String, name: String) = Draft(DraftKind.TICKET, "app", id, values = mapOf("name" to name), base = mapOf("name" to "1"))
        bl.putDraft(account(), draft("app-1", "One"))
        bl.putDraft(account(), draft("app-2", "Two"))
        bl.putDraft(account(token = "new"), draft("app-1", "One, changed"))
        assertEquals(listOf(draft("app-2", "Two"), draft("app-1", "One, changed")), KeyValueBl(context).getDrafts(account()))

        // not shown for others, but kept
        assertTrue(bl.getDrafts(account(login = "bob")).isEmpty())
        assertTrue(bl.getDrafts(account(repo = "other", id = 6)).isEmpty())

        bl.removeDraft(account(), draft("app-1", "").key)
        assertEquals(listOf("app-2"), bl.getDrafts(account()).map { it.id })
        bl.removeDraft(account(), draft("app-2", "").key)
        assertTrue(bl.getDrafts(account()).isEmpty())
    }

    @Test
    fun drafts_belongToTheIdOfTheRepository() {
        fun draft(id: String, name: String) = Draft(DraftKind.TICKET, "app", id, values = mapOf("name" to name), base = mapOf("name" to "1"))
        // from before the ID was stored
        val old = account(id = 0)
        bl.setAccount(old)
        bl.putDraft(old, draft("app-1", "Old"))
        bl.putDraft(old, draft("app-2", "Two"))
        assertEquals(2, bl.getDrafts(old).size)

        bl.putDraft(account(), draft("app-1", "Newer"))
        bl.setAccount(account())
        val expected = listOf(draft("app-2", "Two"), draft("app-1", "Newer"))
        assertEquals(expected, bl.getDrafts(account()))
        assertTrue(bl.getDrafts(old).isEmpty())
        assertEquals("renamed", expected, bl.getDrafts(account(repo = "planning")))
        assertTrue("another one that got the old name", bl.getDrafts(account(id = 6)).isEmpty())
    }
}
