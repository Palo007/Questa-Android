package com.example.data.sync.events

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entities.EventLogEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Between the pull's look at the log and its write a restore can store the same events: each stays there once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventStoreInsertTest {
    @Test fun eventsThatAreThereByNow_areNotStoredAgain() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomEventStore(db)
            fun e(uid: String?, ts: Long) = EventLogEntity(timestamp = ts, kind = "complete", uid = uid, dev = "b")
            assertTrue(store.insertAll(listOf(e("a", 10), e("b", 20))))
            assertTrue(store.insertAll(listOf(e("a", 10), e("b", 20), e("c", 30), e("c", 30), e(null, 5))))
            assertEquals(listOf("a", "b", "c", null), store.since(0).sortedBy { it.uid ?: "z" }.map { it.uid })
        } finally { db.close() }
    }
}
