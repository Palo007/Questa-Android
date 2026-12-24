package com.example.data

import com.example.data.local.entities.EventLogEntity
import com.example.data.sync.SyncDataStore
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.ZoneId

/**
 * WP-8.6 (D17, PX-58) -- launcher taps that could not be applied yet (the boot gate was closed,
 * or the apply failed). Persisted in PENDING_TAPS (§4.3) as a JSON list.
 *
 * Drained on [enqueue], when the BootGate opens (§5.0 B3, via `BootGate.bindTapDrain`) and at the
 * end of every settled round (`SyncManager.tapQueue`).
 * - keeps GATED;
 * - keeps ERROR with `attempts + 1`, and drops it after [MAX_ATTEMPTS] with a synthetic
 *   diagnostic event `tapError`. Tries closer than [ATTEMPT_PAUSE_MS] count as one: every tap and
 *   every round drains, so a full storage used up all of them within seconds;
 * - drops APPLIED / EVENT_ONLY / UNKNOWN / ALREADY_APPLIED (m5).
 */
class LocalTapQueue(
    private val ds: SyncDataStore,
    private val repo: RpgRepository,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val physicalNow: () -> Long = { com.example.data.clock.PhysicalClock.nowMs() }, // clock-ok:tap-physical
    /** Test seam: the apply step (default [applyHabitTap]). */
    private val apply: suspend (TapRecord, Long) -> TapResult = { r, n -> repo.applyHabitTap(r, n, zone()) },
) {
    @Serializable
    internal data class Pending(val rec: TapRecord, val attempts: Int = 0, /** When an attempt was last counted. */ val lastTry: Long = 0)

    private val drainLock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val listSer = ListSerializer(Pending.serializer())

    private fun decodeOrNull(raw: String?): List<Pending>? =
        if (raw.isNullOrEmpty()) emptyList() else try { json.decodeFromString(listSer, raw) } catch (e: Exception) { null }

    private fun decode(raw: String?): List<Pending> = decodeOrNull(raw) ?: emptyList()

    /** A list that cannot be read is kept under its own key; the next tap would overwrite it. */
    private suspend fun setUnreadableAside() {
        val raw = ds.pendingTapsRaw() ?: return
        if (decodeOrNull(raw) == null && ds.setPendingTapsAside(raw)) tapError(null) { put("unreadable", JsonPrimitive(true)) }
    }

    private suspend fun tapError(habitId: String?, details: JsonObjectBuilder.() -> Unit) {
        try {
            repo.insertLog(EventLogEntity(
                timestamp = physicalNow(),
                kind = "tapError",
                taskId = habitId,
                synthetic = true,
                payloadJson = buildJsonObject(details).toString()
            ))
        } catch (e: Exception) {
            // The tap is lost either way, but a silent drop looks like the tap never happened,
            // so leave a trace behind for logcat.
            Log.w(TAG, "could not record tapError for $habitId", e)
        }
    }

    private fun encode(list: List<Pending>): String? = if (list.isEmpty()) null else json.encodeToString(listSer, list)

    /** Queues [rec] (once per id) and drains at once. Returns [rec]'s outcome of that drain. */
    suspend fun enqueue(rec: TapRecord, nowMs: Long = physicalNow()): TapResult {
        setUnreadableAside()
        ds.updatePendingTaps { raw ->
            val cur = decode(raw)
            if (cur.any { it.rec.id == rec.id }) raw else encode(cur + Pending(rec))
        }
        return drain(nowMs).lastOrNull { it.first.id == rec.id }?.second ?: TapResult.ALREADY_APPLIED
    }

    /** Applies every pending tap once, in queue order. */
    suspend fun drain(nowMs: Long): List<Pair<TapRecord, TapResult>> = drainLock.withLock {
        setUnreadableAside()
        val snapshot = decode(ds.pendingTapsRaw())
        if (snapshot.isEmpty()) return@withLock emptyList()
        val out = ArrayList<Pair<TapRecord, TapResult>>(snapshot.size)
        val next = HashMap<String, Pending?>() // id -> replacement (null = drop)
        for (p in snapshot) {
            val r = apply(p.rec, nowMs)
            out += p.rec to r
            next[p.rec.id] = when (r) {
                TapResult.GATED -> p
                // A clock that was set back counts, too; else the tap would wait for it.
                TapResult.ERROR -> if (nowMs - p.lastTry in 0 until ATTEMPT_PAUSE_MS) p else {
                    val attempts = p.attempts + 1
                    if (attempts >= MAX_ATTEMPTS) {
                        tapError(p.rec.habitId) {
                            put("tapId", JsonPrimitive(p.rec.id))
                            put("attempts", JsonPrimitive(attempts))
                        }
                        null
                    } else p.copy(attempts = attempts, lastTry = nowMs)
                }
                else -> {
                    // It keeps its own time: if later events are uploaded already, its month has to go up again.
                    ds.lowerEvtLastUploadTs(p.rec.ts - 1)
                    null
                }
            }
        }
        // One edit: taps enqueued while this drain ran are kept as they are.
        ds.updatePendingTaps { raw ->
            val cur = decode(raw)
            encode(cur.mapNotNull { c -> if (next.containsKey(c.rec.id)) next[c.rec.id] else c })
        }
        out
    }

    suspend fun pending(): List<TapRecord> = decode(ds.pendingTapsRaw()).map { it.rec }

    companion object {
        const val MAX_ATTEMPTS = 3
        const val ATTEMPT_PAUSE_MS = 10 * 60_000L
        private const val TAG = "LocalTapQueue"
    }
}
