package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.saga.data.DamagedFileFactory
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.newGame
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A damaged database file must never turn into an empty game. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DamagedFileTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val file: File get() = context.getDatabasePath(NAME)
    private val damaged: File get() = DamagedFileFactory.damagedFile(context)
    private val game = newGame(1_766_000_000_000L, "Europe/Bratislava", "dev", "g1")

    private fun <T> withStore(block: suspend (LanternStore) -> T): T {
        val db = Room.databaseBuilder(context, LanternDatabase::class.java, NAME)
            .openHelperFactory(DamagedFileFactory(context)).build()
        try {
            return runBlocking { block(LanternStore(db)) }
        } finally {
            db.close()
        }
    }

    @Before fun aStoredGame() = withStore { it.write(Stored(), Stored(game)) }

    @After fun tidy() {
        DamagedFileFactory.drop(context)
        context.deleteDatabase(NAME)
    }

    @Test fun `a sound file is just opened`() {
        assertEquals(game, withStore { it.read() }.game)
        assertFalse(damaged.exists())
    }

    @Test fun `a damaged file is kept and the game counts as damaged`() {
        val garbage = ByteArray(8192) { 0x5A }
        file.writeBytes(garbage)

        val stored = withStore { it.read() }

        assertTrue(stored.broken)
        assertFalse("no update helps here", stored.ofNewerApp)
        assertNull(stored.game)
        assertArrayEquals(garbage, damaged.readBytes())
        assertTrue("also after the next start", withStore { it.read() }.broken)
    }

    /** The file opens, the damage is in the pages of the tables. */
    @Test fun `damage found in the middle of a read counts too`() {
        val bytes = file.readBytes()
        for (at in 4096 until bytes.size) bytes[at] = 0x5A
        file.writeBytes(bytes)
        listOf("-wal", "-shm", "-journal").forEach { File(file.path + it).delete() }

        assertTrue(withStore { it.read() }.broken)
        assertTrue(damaged.exists())
    }

    @Test fun `the reset makes room for a new game`() {
        file.writeBytes(ByteArray(8192) { 0x5A })
        withStore { it.read(); it.clear() }
        DamagedFileFactory.drop(context)
        assertEquals(Stored(), withStore { it.read() })
        assertFalse(damaged.exists())
    }

    /** The app is stopped after the file was moved, before the new database was made. */
    @Test fun `a stop in between does not lose the news`() {
        file.renameTo(damaged)
        assertTrue(withStore { it.read() }.broken)
    }

    private companion object {
        const val NAME = "damaged_file_test.db"
    }
}
