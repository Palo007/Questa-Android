package com.example.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The base is read in pieces (a row over 2 MB cannot be read whole on a phone; the limit itself is not in this test). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncBaseDaoTest {
    @Test fun theTextIsTheSame_whereverThePiecesEnd() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.syncBaseDao()
            assertNull(dao.read())
            val text = "a\uD83C\uDFAFb\u010D\u0301 \u4E2D\uD83D\uDC68\u200D\uD83D\uDC69 end"
            for (json in listOf("", "{}", text, text.repeat(60_000))) {
                dao.writeAtomic("k", null, "r1", json)
                assertEquals(json, dao.read()!!.json)
            }
            dao.writeAtomic("k", "acc", "r2", text)
            for (size in 1..20) {
                val row = dao.readInPieces(size)!!
                assertEquals(listOf("k", "acc", "r2", text), listOf(row.appKey, row.accountId, row.rev, row.json))
            }
        } finally { db.close() }
    }
}
