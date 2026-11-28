package com.forge.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.forge.core.model.PRRecord
import com.forge.core.model.PrType
import com.forge.core.sync.SessionCommand
import com.forge.core.sync.SessionJournal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class SessionStoreTest {

    private lateinit var dir: File
    private lateinit var store: SessionStore

    private val journal = SessionJournal(
        sessionId = "watch-s1",
        startTime = Instant.parse("2026-11-16T07:00:00Z"),
        plan = null,
        menu = emptyList(),
        existingPrs = emptyList(),
        commands = listOf(SessionCommand.UndoLastSet),
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dir = File(context.filesDir, "session-store-test").apply { deleteRecursively(); mkdirs() }
        store = SessionStore(dir)
    }

    @Test
    fun `a session in progress resumes after a restart`() {
        store.writeJournal(journal)
        assertEquals(journal, SessionStore(dir).readResumableJournal())
    }

    @Test
    fun `a session already finished into the outbox is not resumed`() {
        // The app died after the outbox write and before the journal was cleared.
        store.writeJournal(journal)
        store.addToOutbox(journal.sessionId, byteArrayOf(1, 2, 3))

        val restarted = SessionStore(dir)
        assertNull(restarted.readResumableJournal())
        assertNull(restarted.readJournal()) // cleared, so it can't come back later either
        // The finished session is still there to be sent.
        assertEquals(listOf(journal.sessionId), restarted.outbox().map { it.first })
    }

    @Test
    fun `the outbox holds sessions until removed`() {
        store.addToOutbox("a", byteArrayOf(1))
        store.addToOutbox("b", byteArrayOf(2))
        assertEquals(setOf("a", "b"), store.outbox().map { it.first }.toSet())
        assertArrayEquals(byteArrayOf(2), store.outbox().single { it.first == "b" }.second)
        store.removeFromOutbox("a")
        assertEquals(listOf("b"), store.outbox().map { it.first })
    }

    @Test
    fun `local records survive a restart, and none is fine`() {
        assertTrue(store.readRecords().isEmpty())
        val records = listOf(PRRecord("ex-bench-press", "Bench Press", PrType.MAX_WEIGHT, 70.0, LocalDate.of(2026, 11, 16)))
        store.writeRecords(records)
        assertEquals(records, SessionStore(dir).readRecords())
    }
}
