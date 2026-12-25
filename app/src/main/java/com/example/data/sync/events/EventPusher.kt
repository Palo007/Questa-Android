package com.example.data.sync.events

import com.example.data.sync.CanonicalJson
import com.example.data.sync.EventSyncEngine
import com.example.data.sync.EventWatermark
import com.example.data.local.entities.EventLogEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Opti `syncEventsPush(opts)` options: `force` = the shrink-guard override, `forceFullPush` = watermark 0. */
data class PushOpts(val force: Boolean = false, val forceFullPush: Boolean = false)

/** What one push did (for the caller's toast and tests). */
data class PushReport(val uploaded: List<String>, val blocked: List<String>, val toast: String?)

/**
 * WP-8.7 (PX-50, PX-51, PX-52) -- Opti `syncEventsPush` (sync.js:3296-3462), line for line.
 *
 * Own new events select the touched UTC months; each month file is rebuilt in full and
 * overwritten, unless the shrink guard blocks it. The watermark never lands past now and never
 * advances past a blocked month; the 24 h full re-push re-scans from 0. A Dropbox failure throws
 * out of the push before anything is saved, as Opti's `await dbxUploadText` does.
 */
class EventPusher(
    private val w: EventWatermark,
    private val cfg: EvtCfgStore,
    private val store: LocalEventStore,
    private val deviceId: suspend () -> String,
    private val clock: () -> Long,
    private val diag: DiagRing,
    private val ageLimitMs: Long = EvtUploadPolicy.EVENT_AGE_LIMIT_MS,
) {
    suspend fun push(remote: EventsRemote, opts: PushOpts = PushOpts()): PushReport {
        val myDev = deviceId()
        val c = cfg.read()
        val stored = w.get()
        // F84: marks written while the clock was ahead are not believed; else nothing goes up until that date.
        val since = if (stored > clock() + EvtUploadPolicy.MAX_FUTURE_SKEW_MS) 0L else stored
        val fullPushDue = c.fullPushAt != 0L && (clock() - c.fullPushAt).let { it > EvtUploadPolicy.FULL_PUSH_INTERVAL_MS || it < -EvtUploadPolicy.MAX_FUTURE_SKEW_MS }
        var effectiveSince = since
        if (opts.forceFullPush) {
            effectiveSince = 0L
        } else if (fullPushDue) {
            effectiveSince = 0L
        }
        val fresh = store.since(effectiveSince).filter { EvtUploadPolicy.uploadable(it, myDev, effectiveSince) }
        if (fresh.isEmpty()) {
            if (c.fullPushAt == 0L) cfg.saveFullPushAt(clock())
            return PushReport(emptyList(), emptyList(), null)
        }
        val months = fresh.map { EventSyncEngine.evtMonthKey(it.timestamp) }.toSortedSet().toList()
        var maxTs = since
        var anyBlocked = false
        val fileCounts = LinkedHashMap(c.fileCounts)
        val pushBlocked = LinkedHashMap(c.pushBlocked)
        val uploaded = mutableListOf<String>()
        for (mk in months) {
            val (from, to) = EventSyncEngine.evtMonthRange(mk)
            // Too old: no device reads that file any more. Not begun: a wrong clock; it goes up when it begins, not in every round.
            if (EventSyncEngine.evtMonthOlderThan(mk, clock(), ageLimitMs) || from > clock() + EvtUploadPolicy.MAX_FUTURE_SKEW_MS) continue
            var recs = store.inRange(from, to).filter { EvtUploadPolicy.ownMonthRecord(it, myDev) }
            if (recs.isEmpty()) continue
            val fname = "$myDev-$mk.json"
            // F68: events this device uploaded once are gone here. An upload would delete them in Dropbox too,
            // so they come back from there first. With force always: the file is the only one who knows.
            var complete = false
            if (opts.force || (EvtPushGuard.lost(fileCounts[fname], recs) && from >= clock() - ageLimitMs)) {
                if (restoreOwn(remote, fname, recs, myDev, opts.force)) {
                    recs = store.inRange(from, to).filter { EvtUploadPolicy.ownMonthRecord(it, myDev) }
                    complete = true
                }
            }
            when (val d = EvtPushGuard.decide(from, fileCounts[fname], recs, clock(), ageLimitMs, opts.force || complete)) {
                is PushDecision.Blocked -> {
                    anyBlocked = true
                    diag.push("evtPushShrinkBlocked", mapOf(
                        "file" to JsonPrimitive(fname),
                        "local" to JsonPrimitive(d.local),
                        "known" to d.known,
                        "localHash" to JsonPrimitive(d.localHash),
                        "knownHash" to d.knownHash,
                    ))
                    pushBlocked[fname] = buildJsonObject {
                        put("at", JsonPrimitive(clock()))
                        put("local", JsonPrimitive(d.local))
                        d.known?.let { put("known", it) }
                    }
                    continue
                }
                PushDecision.Upload -> Unit
            }
            recs.forEach { if (it.timestamp > maxTs) maxTs = it.timestamp }
            // F115: the file in Dropbox has exactly these events.
            if (!opts.force && EvtPushGuard.sameAsUploaded(fileCounts[fname], recs)) { pushBlocked.remove(fname); continue }
            val body = CanonicalJson.canonicalJsonString(JsonArray(recs.map { EventSyncEngine.buildEventPushJson(it) }))
            remote.uploadText(EventsDir.file(fname), body)
            fileCounts[fname] = EvtPushGuard.fileCountEntry(recs)
            pushBlocked.remove(fname)
            uploaded.add(fname)
        }
        val now = clock()
        val finalMaxTs = EvtUploadPolicy.watermark(maxTs, now)
        val bounded: Map<String, JsonElement> = EvtPushGuard.boundFileCounts(fileCounts, now, ageLimitMs)
        // As on the web: blocked months no device reads any more are not counted for ever.
        val blocked = EvtPushGuard.boundFileCounts(pushBlocked, now, ageLimitMs)
        var newTs = if (anyBlocked) since else finalMaxTs
        // F101: a late tap lowered the mark during the upload: it stays low, so that tap goes up next.
        val current = w.get()
        if (current != stored) newTs = minOf(newTs, current)
        // Opti writes the value outright; through the EventWatermark API that is a raise, or a lower
        // when a poisoned (future) watermark is clamped back to now.
        if (newTs > current) w.advanceTo(newTs) else if (newTs < current) w.lowerTo(newTs)
        val t = clock()
        val fullPushAt = if (opts.forceFullPush || c.fullPushAt == 0L || fullPushDue) t else c.fullPushAt
        cfg.savePush(fullPushAt, bounded, blocked)
        val toast = if (anyBlocked) blockedToast(blocked.size) else null
        return PushReport(uploaded, blocked.keys.toList(), toast)
    }

    /**
     * Stores the own events of the file [fname] that are missing here. True = everything in the file is
     * here now. With [force] a failed download fails the push; without it the guard decides as before.
     */
    private suspend fun restoreOwn(remote: EventsRemote, fname: String, recs: List<EventLogEntity>, myDev: String, force: Boolean): Boolean {
        val file = try {
            remote.downloadRaw(EventsDir.file(fname)) ?: return false
        } catch (e: EventsHttpException) {
            if (force) throw e
            return false
        }
        val rows = try { Json.parseToJsonElement(file.text) as? JsonArray } catch (e: Exception) { null } ?: return false
        val here = recs.mapNotNull { it.uid }.toHashSet()
        val cutoff = clock() - ageLimitMs
        val missing = rows.filterIsInstance<JsonObject>().map { EventSyncEngine.parseIncomingEventJson(it) }
            .filter { it.dev == myDev && !it.uid.isNullOrEmpty() && it.uid !in here && it.timestamp >= cutoff }
        if (missing.isEmpty()) return true
        diag.push("evtPushRestored", mapOf("file" to JsonPrimitive(fname), "count" to JsonPrimitive(missing.size)))
        if (store.insertAll(missing)) return true
        if (force) throw EventsHttpException("events of $fname could not be stored", 0)
        return false
    }

    companion object {
        /** Opti's toast text (sync.js:3460). */
        fun blockedToast(files: Int): String =
            "Sync blocked: $files month file(s) would shrink. Use \"Force Push Events\" in Settings to override."
    }
}
