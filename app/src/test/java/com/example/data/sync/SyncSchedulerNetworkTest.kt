package com.example.data.sync

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

/** The network that is there at the start is no reason for a second round. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncSchedulerNetworkTest {
    @Test fun onlyALaterNetwork_startsARound() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val atStart = cm.activeNetwork
        assertNotNull(atStart)
        val before = shadowOf(cm).networkCallbacks.toSet()
        val rounds = mutableListOf<SyncTrigger>()
        val scheduler = SyncScheduler(context, scope = backgroundScope, localWrites = MutableSharedFlow(), syncFn = { rounds += it; SyncResult.Ok })
        scheduler.start()
        try {
            val callback = (shadowOf(cm).networkCallbacks - before).single()
            runCurrent()
            rounds.clear() // only the network counts here
            callback.onAvailable(atStart!!) // Android does this right after the registration
            runCurrent()
            assertEquals(emptyList<SyncTrigger>(), rounds)
            callback.onAvailable(ShadowNetwork.newInstance(77))
            runCurrent()
            callback.onAvailable(atStart) // back on the first one: a change again
            runCurrent()
            assertEquals(listOf(SyncTrigger.NETWORK, SyncTrigger.NETWORK), rounds)
        } finally {
            scheduler.stop()
        }
    }
}
