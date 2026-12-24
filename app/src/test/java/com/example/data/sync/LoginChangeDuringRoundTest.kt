package com.example.data.sync

import com.example.data.sync.auth.DropboxOAuth
import com.example.data.sync.auth.FakeTokenEndpoint
import com.example.data.sync.auth.InterlockPolicy
import com.example.data.sync.auth.TokenSet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The user connects another account while a round of the old one is still running. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginChangeDuringRoundTest : RoundTestBase() {
    private val other = "dbid:other-account"
    private val endpoint = FakeTokenEndpoint()
    private var opened: RoundDevice? = null

    @org.junit.After fun closeDevice() { opened?.close() }

    private class Step(override val slot: StepSlot, val body: suspend (RoundContext) -> Unit) : SyncRoundStep {
        override val order = 0
        override suspend fun run(r: RoundContext): StepResult { body(r); return StepResult.Continue }
    }

    private suspend fun linked(steps: List<SyncRoundStep>) = RoundDevice(context, "dev-a", roundSteps = steps, oauth = DropboxOAuth(http = endpoint.client)).also {
        opened = it
        it.link()
        InterlockPolicy.allowlist = setOf(FakeDropboxServer.SCRATCH_ACCOUNT_ID, other)
    }

    private suspend fun connectOther(d: RoundDevice) {
        d.tokens.write(TokenSet("access-other", "refresh-other", Long.MAX_VALUE, other))
        d.syncDataStore.markLinked(other)
    }

    @Test fun afterA401_nothingGoesToTheNewAccount() = runBlocking {
        endpoint.tokenAnswers.addLast(FakeTokenEndpoint.Canned(200, """{"access_token":"access-other-2","expires_in":14400}"""))
        lateinit var d: RoundDevice
        d = linked(listOf(Step(StepSlot.EVENTS) { r ->
            connectOther(d)
            fake.scriptNext("/2/files/upload", 401, "{}")
            DropboxService.uploadOverwrite(r.accessToken, "/events/dev-a-202609.json", "[]")
        }))
        d.manager.sync()
        assertEquals("the old token was tried once", 1, fake.requests.count { it.arg?.toString()?.contains("dev-a-202609") == true })
        assertEquals("only with the old login", setOf("access-dev-a"), fake.requests.map { it.bearer }.toSet())
        assertTrue(fake.eventFiles.isEmpty())
    }

    @Test fun theStepsAfterTheChange_doNotRun() = runBlocking {
        lateinit var d: RoundDevice
        var backups = 0
        d = linked(listOf(Step(StepSlot.EVENTS) { connectOther(d) }, Step(StepSlot.BACKUPS) { backups++ }))
        val r = d.manager.sync()
        assertEquals(SyncResult.Error(ErrorKind.NOT_LINKED, SyncManager.LINK_CHANGED_MESSAGE), r)
        assertEquals(0, backups)
        assertEquals(other, d.syncDataStore.accountId.first())
    }
}
