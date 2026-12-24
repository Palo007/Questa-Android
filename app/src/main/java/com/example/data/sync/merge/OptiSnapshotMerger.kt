package com.example.data.sync.merge

import com.example.data.clock.DayStamp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId

/**
 * WP-8.5 -- the merge core: sync.js `merge()` / `_mergeInner()` (:2111-2324) and the helpers
 * it calls (mergeCollection :1324, mergeChecklist :1100, mergeDevices :1598, cleanDevices
 * :1571, mergeDayArray :2028, resolveDailyConflict :997, normalizeDailyResets :1039,
 * _isCronEchoReset :1071, doneDayOf :982, dayStampOf :967), ported 1:1 at Opti 7d5d4f3.
 *
 * Built on the WP-8.4 primitives ([CharTiebreak], [CharAccumulate], [CounterAccumulate],
 * [PauseMerge], [ClampPolicy]). Values are handled as JSON with the JS coercions in [Js], so
 * malformed input behaves as it does in Opti: damaged rows are skipped first ([soundState]), and where
 * Opti still throws a TypeError, this throws [OptiMergeTypeError] (the caller aborts the round).
 *
 * D18: no clock is read here. The physical "now" of the round, the future ceiling, the local
 * day and the zone all come from [MergeContext].
 *
 * Not ported, [DEFERRED_OPEN_QUESTION]: the per-round skew diagnostics (`_skewDiagNote` /
 * `_skewDiagFlush` -> `_qDiagPush`). They never change a merge result.
 *
 * Throttle: `conflictResolved` events go through [MergeContext.throttle]; `missReverted` is not
 * throttled (sync.js :1007, :1011).
 */
class OptiSnapshotMerger : SnapshotMerger {

    override fun merge(base: JsonObject?, local: JsonObject, remote: JsonObject, ctx: MergeContext, sink: ConflictSink): JsonObject {
        val (b, l, r) = soundChecklists(listOf(base ?: EMPTY, local, remote).map(::soundState))
        return mergeSound(b, l, r, ctx, sink)
    }

    /**
     * F86, F90 (sync.js `_soundState`, `_rows`): one damaged row (null, no id) or a list that is none
     * stopped every round for good. Such rows are skipped; what is no list counts as missing, never as empty.
     */
    private fun soundState(st: JsonObject): JsonObject {
        val out = LinkedHashMap(st)
        fun rows(into: MutableMap<String, JsonElement>, key: String, byId: Boolean) {
            val a = into[key] as? JsonArray
            if (a == null) { into.remove(key); return }
            val ok = a.filter { x -> x is JsonObject && (!byId || x["id"].let { it != null && it !is JsonNull }) }
            if (ok.size != a.size) into[key] = JsonArray(ok)
        }
        for (k in listOf("tasks", "rewards", "tags", "devices")) rows(out, k, true)
        rows(out, "deletions", false)
        if (out["monthlyBackups"] !is JsonArray) out.remove("monthlyBackups")
        val an = LinkedHashMap((st["an"] as? JsonObject) ?: EMPTY)
        for (k in listOf("views", "metrics")) rows(an, k, true)
        out["an"] = JsonObject(an)
        return JsonObject(out)
    }

    /** A task whose checklist is no list: another copy of the task counts; without one it loses only the list. */
    private fun soundChecklists(sides: List<JsonObject>): List<JsonObject> {
        fun tasks(st: JsonObject) = (st["tasks"] as? JsonArray).orEmpty().map { it as JsonObject }
        fun whole(t: JsonObject) = t["checklist"].let { it == null || it is JsonNull || it is JsonArray }
        if (sides.all { tasks(it).all(::whole) }) return sides
        val ids = sides.flatMap { st -> tasks(st).filter(::whole).map { Js.mapKey(it["id"]) } }.toSet()
        return sides.map { st ->
            JsonObject(st + ("tasks" to JsonArray(tasks(st).filter { whole(it) || Js.mapKey(it["id"]) !in ids }
                .map { if (whole(it)) it else JsonObject(it + ("checklist" to JsonArray(emptyList()))) })))
        }
    }

    private fun mergeSound(b: JsonObject, local: JsonObject, remote: JsonObject, ctx: MergeContext, sink: ConflictSink): JsonObject {
        val baseAn = b["an"].orEmptyObj()
        val localAn = local["an"].orEmptyObj()
        val remoteAn = remote["an"].orEmptyObj()

        // K1 (:2141-2146): a remote day in THIS device's future has no authority.
        val lCron = Js.orZeroEl(local["lastCron"])
        val rCron = Js.orZeroEl(remote["lastCron"])
        val todayEl = JsonPrimitive(ctx.localToday)
        val rEff = if (Js.gt(rCron, todayEl)) lCron else rCron
        val mergedLastCron: JsonElement = if (Js.ge(lCron, rEff)) lCron else rEff

        // Tombstones (:2150-2167): union remote+local+base, newest `at` per id, 180-day GC.
        val tomb = LinkedHashMap<Any, Pair<JsonElement, Double>>()
        // Dropbox first: with the order of the own base two devices uploaded the same marks in turns, for ever.
        for (d in Js.concatArg(remote["deletions"]) + Js.concatArg(local["deletions"]) + Js.concatArg(b["deletions"])) {
            if (!Js.truthy(d)) continue
            val id = Js.get(d, "id")
            if (id == null || id is JsonNull) continue
            val at = Js.num(Js.get(d, "at"))
            val k = Js.mapKey(id)
            val prev = tomb[k]
            if (prev == null || at > prev.second) {
                // JS Map.set on an existing key keeps its insertion position AND its key.
                tomb[k] = Pair(prev?.first ?: id, at)
            }
        }
        val gcNow = ctx.nowPhysical.toDouble()
        val gcIt = tomb.values.iterator()
        while (gcIt.hasNext()) if (gcNow - gcIt.next().second > TOMBSTONE_MAX_AGE_MS) gcIt.remove()
        val tombAt: Map<Any, Double> = tomb.mapValues { it.value.second }

        val out = LinkedHashMap<String, JsonElement>()
        out["tasks"] = normalizeDailyResetsRaw(mergeCollection(b["tasks"], local["tasks"], remote["tasks"], tombAt, ctx, sink), mergedLastCron, ctx.zone)
        out["rewards"] = mergeCollection(b["rewards"], local["rewards"], remote["rewards"], tombAt, ctx, sink)
        out["tags"] = mergeCollection(b["tags"], local["tags"], remote["tags"], tombAt, ctx, sink)
        out["devices"] = mergeDevicesRaw(b["devices"], local["devices"], remote["devices"], ctx)
        out["an"] = JsonObject(linkedMapOf(
            "views" to mergeCollection(Js.get(baseAn, "views"), Js.get(localAn, "views"), Js.get(remoteAn, "views"), tombAt, ctx, sink),
            "metrics" to mergeCollection(Js.get(baseAn, "metrics"), Js.get(localAn, "metrics"), Js.get(remoteAn, "metrics"), tombAt, ctx, sink),
        ))
        out["pause"] = PauseMerge.merge(b["pause"] as? JsonObject, local["pause"] as? JsonObject, remote["pause"] as? JsonObject, ctx.futureCeil, ctx.localSavedAt)
            ?: JsonObject(emptyMap())
        out["history"] = mergeDayArrayRaw(b["history"], local["history"], remote["history"], ctx.zone)
        out["charHistory"] = mergeDayArrayRaw(b["charHistory"], local["charHistory"], remote["charHistory"], ctx.zone)
        out["monthlyBackups"] = monthlyBackups(local["monthlyBackups"], remote["monthlyBackups"])
        out["lastCron"] = mergedLastCron
        out["deletions"] = JsonArray(tomb.values.map { (id, at) -> JsonObject(linkedMapOf("id" to id, "at" to Js.jsonNum(at))) })
        out["char"] = mergeChar(b, local, remote, mergedLastCron, tombAt[Js.mapKey(JsonPrimitive(CharTiebreak.CHAR_MARK))], ctx, sink)
        return JsonObject(out)
    }

    // ---------------------------------------------------------------------------------------
    // Public card API (plan §5 WP-8.5)
    // ---------------------------------------------------------------------------------------

    /** sync.js `doneDayOf` (:982): `Number(doneDay) || dayStampOf(doneAt || 0)`. 0 when none. */
    fun doneDayOf(t: JsonObject?, zone: ZoneId): DayStamp = toDay(doneDayOfD(t, zone))

    /** sync.js `resolveDailyConflict(l, r, localDeviceId, remoteDeviceId)` (:997). Emits missReverted to [sink]. */
    fun resolveDailyConflict(l: JsonObject, r: JsonObject, ctx: MergeContext, sink: ConflictSink = ConflictSink { }): JsonObject =
        resolveDailyConflictRaw(l, r, null, ctx, sink) as JsonObject

    /** sync.js `_isCronEchoReset(l, r)` (:1071); `today` is [MergeContext.localToday]. */
    fun isCronEchoReset(side: JsonObject, other: JsonObject, ctx: MergeContext): Boolean = isCronEchoResetRaw(side, other, ctx)

    /** sync.js `mergeChecklist(baseArr, localArr, remoteArr, preferLocal)` (:1100); [splice] is `preferLocal`. */
    fun mergeChecklist(base: JsonArray?, l: JsonArray, r: JsonArray, splice: Boolean, ctx: MergeContext): JsonArray =
        mergeChecklistRaw(base, l, r, splice, ctx)

    /**
     * CR-KT-015 `mergeAttachments(base, local, remote)`: union of local + remote ids; an id in
     * [base] and missing on one side is removed; [base] null = pure union (nothing is treated as
     * removed). Items are immutable, so each one is taken from whichever side has it (local
     * first). Order: `addedAt` ascending, then `id`. Idempotent. Fixture shared/fixtures/CR-KT-015.
     */
    fun mergeAttachments(base: JsonArray?, l: JsonArray, r: JsonArray): JsonArray =
        mergeAttachmentsRaw(base, l, r)

    /** sync.js `cleanDevices(arr)` (:1571). */
    fun cleanDevices(a: JsonArray): JsonArray = cleanDevicesRaw(a)

    /** sync.js `mergeDevices(baseArr, localArr, remoteArr, localDeviceId, remoteDeviceId)` (:1598). */
    fun mergeDevices(b: JsonArray?, l: JsonArray, r: JsonArray, ctx: MergeContext): JsonArray = mergeDevicesRaw(b, l, r, ctx)

    /** sync.js `mergeDayArray(localArr, remoteArr, baseArr)`. */
    fun mergeDayArray(b: JsonArray?, l: JsonArray, r: JsonArray, zone: ZoneId): JsonArray = mergeDayArrayRaw(b, l, r, zone)

    /** sync.js `normalizeDailyResets(tasks, mergedLastCron)` (:1039). */
    fun normalizeDailyResets(tasks: JsonArray, mergedLastCron: DayStamp, zone: ZoneId): JsonArray =
        normalizeDailyResetsRaw(tasks, JsonPrimitive(mergedLastCron), zone)

    /** sync.js mergedLastCron (:2141-2146), on day stamps. */
    fun mergedLastCron(local: DayStamp, remote: DayStamp, localToday: DayStamp): DayStamp {
        val rEff = if (remote > localToday) local else remote
        return if (local >= rEff) local else rEff
    }

    // ---------------------------------------------------------------------------------------
    // mergeCollection (:1324-1560)
    // ---------------------------------------------------------------------------------------

    private class Keyed(val id: JsonElement?, val value: JsonElement)

    /** `new Map((arr || []).map(x => [x.id, x]))`: later duplicates replace the value, keep the slot. */
    private fun keyedMap(arr: JsonElement?, what: String): LinkedHashMap<Any, Keyed> {
        val m = LinkedHashMap<Any, Keyed>()
        for (x in Js.arrayOrThrow(arr, what)) {
            val id = Js.getOrThrow(x, "id")
            val k = Js.mapKey(id)
            m[k] = Keyed(m[k]?.id ?: id, x)
        }
        return m
    }

    internal fun mergeCollection(
        baseArr: JsonElement?,
        localArr: JsonElement?,
        remoteArr: JsonElement?,
        tomb: Map<Any, Double>?,
        ctx: MergeContext,
        sink: ConflictSink,
    ): JsonArray {
        val localDev = ctx.localDev
        val remoteDev = ctx.remoteDev
        val baseMap = keyedMap(baseArr, "base")
        val localMap = keyedMap(localArr, "local")
        val remoteMap = keyedMap(remoteArr, "remote")
        val ids = LinkedHashMap<Any, JsonElement?>()
        for (m in listOf(baseMap, localMap, remoteMap)) for ((k, v) in m) if (k !in ids) ids[k] = v.id
        val result = LinkedHashMap<Any, JsonElement>()

        for ((key, idEl) in ids) {
            val b = baseMap[key]?.value
            val localHad = key in localMap
            val remoteHad = key in remoteMap
            val l = localMap[key]?.value
            val r = remoteMap[key]?.value
            // F4: the echo of the other device's new day (see isCronEchoReset) is no change.
            val localChanged = !Js.deepEqual(l, b) && !(!Js.truthy(b) && isCronEchoResetRaw(r, l, ctx))
            val remoteChanged = !Js.deepEqual(r, b) && !isCronEchoResetRaw(if (Js.truthy(b)) b else l, r, ctx)

            if (!localChanged && !remoteChanged) {
                if (Js.truthy(b)) result[key] = b!!
                continue
            }
            if (localChanged && !remoteChanged) {
                // GUARD 3 (:1381-1383): RAW operand (inverted polarity).
                val savedAt = ctx.localSavedAt
                if (Js.truthy(b) && localHad && savedAt != null) {
                    if (ClampPolicy.uaRawD(b) >= savedAt.toDouble()) { result[key] = b!!; continue }
                }
                if (localHad) result[key] = l!!
                else if (Js.truthy(b)) result[key] = b!! // TOMBSTONE MODEL: local absence is not a deletion
                continue
            }
            if (!localChanged && remoteChanged) {
                if (remoteHad) {
                    // GUARD 1 (CR-PWA-005, F63): only the unchanged LOCAL side is clamped. Its stamp from
                    // the future made this device undo every real edit of the others. `r` stays RAW.
                    if (localHad && ClampPolicy.clampD(ClampPolicy.uaRawD(l), ctx.futureCeil) > ClampPolicy.uaRawD(r)) {
                        var w: JsonElement = l!!
                        val lc = Js.get(l, "checklist"); val rc = Js.get(r, "checklist")
                        if (lc is JsonArray || rc is JsonArray) {
                            // NO base (2026-09-18 round 2): GUARD 1 has declared the base unreliable.
                            w = Js.assign(l, "checklist" to mergeChecklistRaw(null, Js.orEmptyArr(lc), Js.orEmptyArr(rc), true, ctx))
                        }
                        // CR-KT-015: same as the checklist, base = null here (union; a remove may come back).
                        w = spliceAttachments(w, null, l, r)
                        result[key] = w
                    } else {
                        result[key] = r!!
                    }
                } else {
                    if (localHad) result[key] = l!! // TOMBSTONE MODEL: remote absence is not a deletion
                }
                continue
            }
            // both changed relative to base
            if (localHad && !remoteHad) { result[key] = l!!; continue }
            if (!localHad && remoteHad) { result[key] = r!!; continue }
            if (!localHad && !remoteHad) { if (Js.truthy(b)) result[key] = b!!; continue }

            var winner: JsonElement
            var missed: JsonElement? = null
            var unticked: JsonElement? = null
            if (isDaily(l) || isDaily(r)) {
                fun ua(x: JsonElement?) = ClampPolicy.clampD(ClampPolicy.uaRawD(x), ctx.futureCeil)
                winner = resolveDailyConflictRaw(l!!, r!!, b, ctx, sink)
                // An un-tick decides only what belongs to the tick: a newer copy keeps its note, title, ...
                val kept = if (winner === l) r else l
                if (isUntick(b, winner, kept, ctx) && ua(kept) > ua(winner)) { unticked = winner; winner = kept }
                // Won only by the miss that a new day wrote (no edit): the newer copy of the user counts,
                // with the result of that new day (see runCron).
                val other = if (winner === l) r else l
                val day = dailyEventDay(winner, ctx)
                if (unticked == null && !Js.truthy(Js.get(winner, "done")) && day > dailyEventDay(other, ctx) && missedOnIs(winner, day) &&
                    ua(other) > ua(winner)
                ) { missed = winner; winner = other }
            } else {
                val luc = ClampPolicy.clampFutureD(Js.orZeroEl(Js.get(l, "updatedAt")), ctx.futureCeil)
                val ruc = ClampPolicy.clampFutureD(Js.orZeroEl(Js.get(r, "updatedAt")), ctx.futureCeil)
                winner = if (luc == ruc && remoteDev != null) {
                    if (localDev != remoteDev) (if (remoteDev > localDev) r!! else l!!)
                    else (if (luc > ruc) l!! else r!!)
                } else {
                    if (luc > ruc) l!! else r!!
                }
            }
            // Winner identity captured BEFORE the rebuilds below (2026-09-18 round 2).
            val winIsLocal = winner === l
            unticked?.let { u ->
                winner = Js.assign(winner, "done" to FALSE, "streak" to Js.get(u, "streak"), "value" to Js.get(u, "value"),
                    "history" to Js.get(u, "history"), "_gr" to JsonNull, "doneAt" to null, "doneDay" to null, "_histCreated" to null,
                    "missedOn" to Js.get(u, "missedOn").takeIf { Js.truthy(it) })
            }
            missed?.let { m ->
                winner = Js.assign(winner, "done" to FALSE, "missedOn" to Js.get(m, "missedOn"), "streak" to Js.get(m, "streak"),
                    "value" to Js.get(m, "value"), "history" to Js.get(m, "history"))
            }

            val lc = Js.get(l, "checklist"); val rc = Js.get(r, "checklist")
            if (lc is JsonArray || rc is JsonArray) {
                val cl = mergeChecklistRaw(if (Js.truthy(b)) Js.get(b, "checklist") else null, Js.orEmptyArr(lc), Js.orEmptyArr(rc), winIsLocal, ctx)
                winner = Js.assign(winner, "checklist" to cl)
            }
            // CR-KT-015: the attachments splice, next to the checklist splice (sync.js :1498-1504).
            winner = spliceAttachments(winner, if (Js.truthy(b)) Js.get(b, "attachments") else null, l, r)
            // K3: habit counters accumulate, AFTER the checklist splice.
            if (l is JsonObject && r is JsonObject && winner is JsonObject) {
                winner = CounterAccumulate.accumulate(b as? JsonObject, l, r, winner, localDev, remoteDev, ctx.localToday)
            }
            // A daily can win with the older stamp (by its day). The other device would then keep its own
            // newer copy (GUARD 1) and undo this result, so the winner takes the newer stamp.
            val newest = Js.max(ClampPolicy.clampD(ClampPolicy.uaRawD(l), ctx.futureCeil), ClampPolicy.clampD(ClampPolicy.uaRawD(r), ctx.futureCeil))
            if (ClampPolicy.uaRawD(winner) < newest) winner = Js.assign(winner, "updatedAt" to Js.jsonNum(newest))
            // T4: one conflictResolved per task id per round.
            if (ctx.throttle.firstTime("task:" + Js.jsString(idEl))) {
                val rd: JsonElement = remoteDev?.let { JsonPrimitive(it) } ?: JsonNull
                val ld: JsonElement = JsonPrimitive(localDev)
                val type = Js.get(winner, "type")
                val title = Js.get(winner, "title")
                val byDay = Js.strictEq(type, DAILY) &&
                    dailyEventDay(if (winIsLocal) l else r, ctx) > dailyEventDay(if (winIsLocal) r else l, ctx)
                sink.emit(ConflictEvent(
                    kind = ConflictEvent.CONFLICT_RESOLVED,
                    taskType = if (Js.truthy(type)) type else JsonPrimitive("task"),
                    taskId = idEl,
                    taskTitle = if (Js.truthy(title)) title else JsonPrimitive(""),
                    winner = if (winIsLocal) "local" else "remote",
                    loser = if (winIsLocal) "remote" else "local",
                    winnerDev = if (winIsLocal) ld else rd,
                    loserDev = if (winIsLocal) rd else ld,
                    reason = if (byDay) ConflictEvent.REASON_DAILY_DAY else ConflictEvent.REASON_RECENCY,
                ))
            }
            result[key] = winner
        }

        // TOMBSTONE OVERLAY (:1534-1550): RAW on both operands.
        if (!tomb.isNullOrEmpty()) {
            val it = result.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val ts = tomb[e.key] ?: continue
                if (ts >= ClampPolicy.uaRawD(e.value)) it.remove()
            }
        }
        return JsonArray(mergeOrder(baseArr, localArr, remoteArr, result))
    }

    /**
     * F48 (sync.js `_mergeOrder`): the order both devices agree on. "Local order first" gave every
     * device its own, so they uploaded in turns for ever. This side's order counts only if it moved
     * something since the base; else the remote order. What only the other list has goes behind the
     * entry it follows there, at the top if it is first (new tasks are added at the top).
     */
    private fun mergeOrder(baseArr: JsonElement?, localArr: JsonElement?, remoteArr: JsonElement?, result: LinkedHashMap<Any, JsonElement>): List<JsonElement> {
        fun ids(arr: JsonElement?) = Js.arrayOrThrow(arr, "collection").mapTo(LinkedHashSet<Any>()) { Js.mapKey(Js.getOrThrow(it, "id")) }
        val b = ids(baseArr); val l = ids(localArr); val r = ids(remoteArr)
        val moved = l.filter { it in b } != b.filter { it in l }
        val main = (if (moved) l else r).filter { it in result }
        val inMain = main.toHashSet()
        val top = ArrayList<Any>()
        val behind = HashMap<Any, ArrayList<Any>>()
        var list = top
        for (id in if (moved) r else l) {
            if (id in inMain) list = behind.getOrPut(id) { ArrayList() }
            else if (id in result) list.add(id)
        }
        val out = LinkedHashSet<Any>(top)
        for (id in main) { out.add(id); behind[id]?.let { out.addAll(it) } }
        out.addAll(result.keys) // only in the base
        return out.map { result.getValue(it) }
    }

    private fun isDaily(x: JsonElement?): Boolean = Js.truthy(x) && Js.strictEq(Js.get(x, "type"), DAILY)

    // ---------------------------------------------------------------------------------------
    // Daily helpers (:967-1086)
    // ---------------------------------------------------------------------------------------

    private fun doneDayOfD(x: JsonElement?, zone: ZoneId): Double {
        if (!Js.truthy(x)) return 0.0
        val d = Js.num(Js.get(x, "doneDay"))
        return if (d != 0.0) d else dayStampOfD(Js.orZeroEl(Js.get(x, "doneAt")), zone)
    }

    /** F53: a day later than tomorrow comes from a wrong clock and decides nothing (tomorrow is possible in another time zone). */
    private fun dayIsWrong(day: Double, ctx: MergeContext): Boolean = day > dayStampOfD(JsonPrimitive(ctx.nowPhysical + 86_400_000L), ctx.zone)

    private fun dailyEventDay(x: JsonElement?, ctx: MergeContext): Double {
        if (!Js.truthy(x)) return 0.0
        val done = doneDayOfD(x, ctx.zone)
        val missed = Js.number(Js.orZeroEl(Js.get(x, "missedOn")))
        return Js.max(if (dayIsWrong(done, ctx)) 0.0 else done, if (dayIsWrong(missed, ctx)) 0.0 else missed)
    }

    /**
     * F64: an un-tick leaves no day behind, so rule 1 would always bring the tick back. With the base
     * it is visible: [u] took back the very tick that the other side only still has.
     */
    private fun isUntick(b: JsonElement?, u: JsonElement, o: JsonElement, ctx: MergeContext): Boolean {
        if (!Js.truthy(b) || !Js.truthy(Js.get(b, "done"))) return false
        val day = doneDayOfD(b, ctx.zone)
        if (Js.orZero(day) == 0.0 || !Js.truthy(u) || !Js.truthy(o)) return false
        return !Js.truthy(Js.get(u, "done")) && !Js.truthy(Js.get(u, "doneAt")) && !Js.truthy(Js.get(u, "doneDay")) &&
            ClampPolicy.uaRawD(u) > ClampPolicy.uaRawD(b) && dailyEventDay(o, ctx) == day && doneDayOfD(o, ctx.zone) == day &&
            Js.number(Js.get(o, "doneAt")) == Js.number(Js.get(b, "doneAt"))
    }

    /** `(x.missedOn || 0) === day` (strict: a string missedOn never equals a number). */
    private fun missedOnIs(x: JsonElement?, day: Double): Boolean {
        val m = Js.orZeroEl(Js.get(x, "missedOn"))
        return Js.isNumber(m) && Js.number(m) == day
    }

    private fun resolveDailyConflictRaw(l: JsonElement, r: JsonElement, b: JsonElement?, ctx: MergeContext, sink: ConflictSink): JsonElement {
        if (isUntick(b, l, r, ctx)) return l
        if (isUntick(b, r, l, ctx)) return r
        val zone = ctx.zone
        val led = dailyEventDay(l, ctx)
        val red = dailyEventDay(r, ctx)
        if (led != red) return if (led > red) l else r // rule 1 (NaN: != true, > false -> r, as JS)
        val ledT = Js.orZero(led) != 0.0
        val redT = Js.orZero(red) != 0.0
        val lDoneToday = Js.truthy(l) && ledT && doneDayOfD(l, zone) == led
        val rDoneToday = Js.truthy(r) && redT && doneDayOfD(r, zone) == red
        val lMissToday = Js.truthy(l) && ledT && missedOnIs(l, led)
        val rMissToday = Js.truthy(r) && redT && missedOnIs(r, red)
        val won = if (lDoneToday && rMissToday && !rDoneToday) l else if (rDoneToday && lMissToday && !lDoneToday) r else null
        if (won != null) {
            val id = Js.get(won, "id")
            if (ctx.throttle.firstTime("miss:" + Js.jsString(id))) // once per round, like conflictResolved
                sink.emit(ConflictEvent(ConflictEvent.MISS_REVERTED, taskType = DAILY, taskId = id, taskTitle = Js.get(won, "title"), day = Js.jsonNum(led)))
            return won
        }
        // rule 3: clamped updatedAt, deviceId tiebreak on an exact tie.
        val luc = ClampPolicy.clampFutureD(Js.orZeroEl(Js.get(l, "updatedAt")), ctx.futureCeil)
        val ruc = ClampPolicy.clampFutureD(Js.orZeroEl(Js.get(r, "updatedAt")), ctx.futureCeil)
        val rd = ctx.remoteDev
        if (luc == ruc && rd != null) {
            val ld = ctx.localDev
            if (ld != rd) return if (rd > ld) r else l
        }
        return if (luc > ruc) l else r
    }

    private fun normalizeDailyResetsRaw(tasks: JsonArray, mergedLastCron: JsonElement, zone: ZoneId): JsonArray {
        val cron = Js.number(Js.orZeroEl(mergedLastCron))
        return JsonArray(tasks.map { t ->
            // Known limit: an old subtask tick can survive here. Its day is unknown (touchedAt is only a
            // time), so clearing it lost ticks of today in other time zones.
            if (!Js.truthy(t) || !Js.strictEq(Js.get(t, "type"), DAILY) || !Js.truthy(Js.get(t, "done"))) return@map t
            if (doneDayOfD(t, zone) < cron) {
                val cl = Js.get(t, "checklist")
                if (cl is JsonArray) Js.assign(t, "done" to FALSE, "checklist" to JsonArray(cl.map { c -> Js.assign(c, "done" to FALSE) }))
                else Js.assign(t, "done" to FALSE)
            } else t
        })
    }

    private fun isCronEchoResetRaw(l: JsonElement?, r: JsonElement?, ctx: MergeContext): Boolean {
        if (!Js.truthy(l) || !Js.truthy(r)) return false
        if (!Js.strictEq(Js.get(l, "type"), DAILY) && !Js.strictEq(Js.get(r, "type"), DAILY)) return false
        if (!Js.strictEq(Js.get(l, "done"), TRUE) || !Js.strictEq(Js.get(r, "done"), FALSE)) return false
        if (ClampPolicy.uaRawD(l) != ClampPolicy.uaRawD(r)) return false // RAW: a real edit bumps updatedAt
        val da = Js.num(Js.get(r, "doneAt"))
        if (da == 0.0) return false // doneAt retracted -> a real un-tick
        val day = doneDayOfD(r, ctx.zone)
        return day >= ctx.localToday.toDouble() && !dayIsWrong(day, ctx)
    }

    // ---------------------------------------------------------------------------------------
    // mergeChecklist (:1100-1188)
    // ---------------------------------------------------------------------------------------

    // ---------------------------------------------------------------------------------------
    // CR-KT-015 attachments splice
    // ---------------------------------------------------------------------------------------

    /**
     * sync.js call sites (:1466, :1550) + `_withAttachments` (:1222): when either side holds an
     * array, the winner is copied with the merged `attachments`, or with the key DELETED when the
     * merge is empty (writers never write `[]`). No side has an array -> winner unchanged.
     */
    private fun spliceAttachments(winner: JsonElement, baseArr: JsonElement?, l: JsonElement?, r: JsonElement?): JsonElement {
        val la = Js.get(l, "attachments"); val ra = Js.get(r, "attachments")
        if (la !is JsonArray && ra !is JsonArray) return winner
        val merged = mergeAttachmentsRaw(baseArr, la, ra)
        // Js.assign with a null value = `delete t.attachments`.
        return Js.assign(winner, "attachments" to merged.takeIf { it.isNotEmpty() })
    }

    private fun attachmentsSafe(arr: JsonElement?): List<JsonObject> =
        (arr as? JsonArray).orEmpty().mapNotNull { x ->
            (x as? JsonObject)?.takeIf { (it["id"] as? JsonPrimitive)?.let { p -> p.isString && p.content.isNotEmpty() } == true }
        }

    private fun attachmentId(x: JsonObject): String = (x["id"] as JsonPrimitive).content

    private fun mergeAttachmentsRaw(baseArr: JsonElement?, localArr: JsonElement?, remoteArr: JsonElement?): JsonArray {
        val baseIds: Set<String>? = if (baseArr == null || baseArr is JsonNull) null
            else attachmentsSafe(baseArr).map { attachmentId(it) }.toSet()
        val local = LinkedHashMap<String, JsonObject>(); for (x in attachmentsSafe(localArr)) local.putIfAbsent(attachmentId(x), x)
        val remote = LinkedHashMap<String, JsonObject>(); for (x in attachmentsSafe(remoteArr)) remote.putIfAbsent(attachmentId(x), x)
        val out = ArrayList<JsonObject>()
        for (id in LinkedHashSet(local.keys + remote.keys)) {
            val inL = id in local; val inR = id in remote
            if (baseIds != null && id in baseIds && !(inL && inR)) continue // removed on one side
            out.add(local[id] ?: remote.getValue(id))
        }
        out.sortWith(compareBy<JsonObject>({ Js.num(it["addedAt"]) }, { attachmentId(it) }))
        return JsonArray(out)
    }

    private fun checklistSafe(arr: JsonElement?): List<JsonElement> =
        Js.arrayOrThrow(arr, "checklist").filter { x -> Js.truthy(x) && Js.get(x, "id").let { it != null && it !is JsonNull } }

    private fun mergeChecklistRaw(baseArr: JsonElement?, localArr: JsonElement?, remoteArr: JsonElement?, preferLocal: Boolean, ctx: MergeContext): JsonArray {
        val baseMap = LinkedHashMap<Any, JsonElement>()
        for (x in checklistSafe(baseArr)) baseMap[Js.mapKey(Js.get(x, "id"))] = x
        val localSafe = checklistSafe(localArr)
        val remoteSafe = checklistSafe(remoteArr)
        val localMap = LinkedHashMap<Any, JsonElement>(); for (x in localSafe) localMap[Js.mapKey(Js.get(x, "id"))] = x
        val remoteMap = LinkedHashMap<Any, JsonElement>(); for (x in remoteSafe) remoteMap[Js.mapKey(Js.get(x, "id"))] = x
        val idEls = LinkedHashMap<Any, JsonElement?>()
        for (x in localSafe + remoteSafe) { val k = Js.mapKey(Js.get(x, "id")); if (k !in idEls) idEls[k] = Js.get(x, "id") }

        val result = LinkedHashMap<Any, JsonElement>()
        for ((key, idEl) in idEls) {
            val b = baseMap[key]
            val l = localMap[key]
            val r = remoteMap[key]
            if (l != null && r != null) {
                if (Js.deepEqual(l, r)) { result[key] = l; continue }
                val bText: JsonElement? = if (b != null) Js.get(b, "text") else null
                val bDone: Boolean? = if (b != null) Js.truthy(Js.get(b, "done")) else null
                val lText = Js.get(l, "text"); val rText = Js.get(r, "text")
                val lTextChanged = !Js.strictEq(lText, bText)
                val rTextChanged = !Js.strictEq(rText, bText)
                val lDone = Js.truthy(Js.get(l, "done")); val rDone = Js.truthy(Js.get(r, "done"))
                val lDoneChanged = lDone != bDone
                val rDoneChanged = rDone != bDone
                val lt = Js.orZeroEl(Js.get(l, "touchedAt")); val rt = Js.orZeroEl(Js.get(r, "touchedAt"))
                // F1: clamped copies for the two comparisons ONLY; Math.max below stays raw.
                val ltc = ClampPolicy.clampFutureD(lt, ctx.futureCeil)
                val rtc = ClampPolicy.clampFutureD(rt, ctx.futureCeil)
                val text: JsonElement? = when {
                    lTextChanged && !rTextChanged -> lText
                    !lTextChanged && rTextChanged -> rText
                    !lTextChanged && !rTextChanged -> if (bText != null) bText else if (rText != null && rText !is JsonNull) rText else lText
                    Js.strictEq(lText, rText) -> lText
                    ltc != rtc -> if (ltc > rtc) lText else rText
                    else -> if (preferLocal) lText else rText
                }
                // A new day clears `done` but not touchedAt. Against that, a tick of the user counts even
                // when it only brings back the value of the base (ticked yesterday and again today).
                val bt = Js.orZeroEl(if (b != null) Js.get(b, "touchedAt") else null)
                val done: Boolean = when {
                    lDoneChanged && !rDoneChanged -> if (Js.strictEq(lt, bt) && rtc > Js.number(bt)) rDone else lDone
                    !lDoneChanged && rDoneChanged -> if (Js.strictEq(rt, bt) && ltc > Js.number(bt)) lDone else rDone
                    !lDoneChanged && !rDoneChanged -> bDone ?: rDone
                    lDone == rDone -> lDone
                    ltc != rtc -> if (ltc > rtc) lDone else rDone
                    else -> if (preferLocal) lDone else rDone
                }
                val touchedAt = Js.max(Js.number(lt), Js.number(rt))
                val touched = !(touchedAt.isNaN() || touchedAt == 0.0)
                result[key] = Js.assign(if (preferLocal) l else r,
                    "id" to idEl, "text" to text, "done" to JsonPrimitive(done),
                    "touchedAt" to (if (touched) Js.jsonNum(touchedAt) else null))
                continue
            }
            val survivor = l ?: r!!
            if (b == null) { result[key] = survivor; continue } // pure addition: never a deletion
            // Site 1 of 4: RAW -- the else branch is "deletion wins".
            val survivorTouchedAt = Js.orZeroEl(Js.get(survivor, "touchedAt"))
            val baseTouchedAt = Js.orZeroEl(Js.get(b, "touchedAt"))
            if (Js.gt(survivorTouchedAt, baseTouchedAt)) result[key] = survivor
        }

        val out = ArrayList<JsonElement>()
        val placed = HashSet<Any>()
        for (x in (if (preferLocal) localSafe else remoteSafe) + (if (preferLocal) remoteSafe else localSafe)) {
            val k = Js.mapKey(Js.get(x, "id"))
            val v = result[k]
            if (v != null && placed.add(k)) out += v
        }
        return JsonArray(out)
    }

    // ---------------------------------------------------------------------------------------
    // Devices (:1571-1654)
    // ---------------------------------------------------------------------------------------

    private fun nameOf(x: JsonElement?): String {
        val n = Js.get(x, "name")
        return if (n is JsonPrimitive && n !is JsonNull && n.isString) Js.jsTrim(n.content) else ""
    }

    /** `!nameOf(x) && ((x.updatedAt) || 0) === 0`: a truthy updatedAt is never the number 0. */
    private fun isJunk(x: JsonElement?): Boolean = nameOf(x).isEmpty() && !Js.truthy(Js.get(x, "updatedAt"))

    // [DEFERRED_OPEN_QUESTION] a string updatedAt would make JS `+` concatenate; numeric here.
    private fun score(x: JsonElement?): Double =
        if (isJunk(x)) -1.0 else Js.num(Js.get(x, "updatedAt")) + (if (nameOf(x).isNotEmpty()) 0.5 else 0.0)

    private fun cleanDevicesRaw(arr: JsonElement?): JsonArray {
        if (arr !is JsonArray) return JsonArray(emptyList())
        val byId = LinkedHashMap<Any, JsonElement>()
        for (d in arr) {
            if (!Js.truthy(d) || !Js.truthy(Js.get(d, "id"))) continue
            val k = Js.mapKey(Js.get(d, "id"))
            val prev = byId[k]
            if (prev == null) { byId[k] = d; continue }
            if (score(d) > score(prev)) byId[k] = d
        }
        return JsonArray(byId.values.toList())
    }

    private fun mergeDevicesRaw(baseArr: JsonElement?, localArr: JsonElement?, remoteArr: JsonElement?, ctx: MergeContext): JsonArray {
        val baseMap = keyedMap(baseArr, "base.devices")
        val localMap = keyedMap(localArr, "local.devices")
        val remoteMap = keyedMap(remoteArr, "remote.devices")
        val ids = LinkedHashSet<Any>().apply { addAll(baseMap.keys); addAll(localMap.keys); addAll(remoteMap.keys) }
        val result = LinkedHashMap<Any, JsonElement>()
        fun sc(d: JsonElement?): Double = if (!Js.truthy(d)) -2.0 else score(d)
        for (key in ids) {
            val b = baseMap[key]?.value
            val l = localMap[key]?.value
            val r = remoteMap[key]?.value
            val localChanged = !Js.deepEqual(l, b)
            val remoteChanged = !Js.deepEqual(r, b)
            if (!localChanged && !remoteChanged) { if (Js.truthy(b)) result[key] = b!!; continue }
            val sl = sc(l); val sr = sc(r)
            val winner: JsonElement? = when {
                sl > sr -> l
                sr > sl -> r
                else -> {
                    val ld = ctx.localDev
                    val rd = ctx.remoteDev ?: firstOtherId(remoteArr, ld)
                    if (rd != null && ld != rd) (if (rd > ld) r else l) else l
                }
            }
            if (Js.truthy(winner)) result[key] = winner!!
        }
        return cleanDevicesRaw(JsonArray(mergeOrder(baseArr, localArr, remoteArr, result)))
    }

    /** `(arr||[]).map(d => d && d.id).filter(id => id && id !== ld)[0] || null` (:1641-1642, :2285-2286). */
    private fun firstOtherId(arr: JsonElement?, ld: String): String? {
        for (d in Js.arrayOrThrow(arr, "devices")) {
            val id = if (Js.truthy(d)) Js.get(d, "id") else d
            if (!Js.truthy(id)) continue
            val s = (id as? JsonPrimitive)?.content ?: continue
            if ((id as JsonPrimitive).isString && s == ld) continue
            return s
        }
        return null
    }

    // ---------------------------------------------------------------------------------------
    // mergeDayArray (:2028-2100)
    // ---------------------------------------------------------------------------------------

    /**
     * One row per local day; a row wins or loses as a whole. F36: the later row counts, because a
     * death lowers level and XP. If only one side changed the day since the base its row counts, or an
     * app with the old rule (higher level) and this one would upload in turns.
     */
    private fun mergeDayArrayRaw(baseArr: JsonElement?, localArr: JsonElement?, remoteArr: JsonElement?, zone: ZoneId): JsonArray {
        fun date(x: JsonElement) = Js.number(Js.orZeroEl(Js.get(x, "date")))
        fun later(a: JsonElement, b: JsonElement) = if (date(a) != date(b)) date(a) > date(b) else Js.stableStringify(a) > Js.stableStringify(b)
        fun byDay(arr: JsonElement?): LinkedHashMap<Double, JsonElement> {
            val days = LinkedHashMap<Double, JsonElement>()
            for (x in (arr as? JsonArray).orEmpty()) {
                if (!Js.truthy(x) || !Js.isObjectLike(x)) continue // malformed row skipped
                val day = dayStampOfD(Js.orZeroEl(Js.get(x, "date")), zone).let { if (it == 0.0) 0.0 else it }
                val cur = days[day]
                if (cur == null || later(x, cur)) days[day] = x
            }
            return days
        }
        val base = byDay(baseArr)
        val out = byDay(localArr)
        for ((day, r) in byDay(remoteArr)) {
            val l = out[day]
            val b = base[day]
            if (l == null || (b != null && Js.deepEqual(l, b)) || later(r, l)) out[day] = r
        }
        // A row without a usable date counts as 0: a comparator that calls it equal to all can throw.
        fun sortKey(x: JsonElement) = date(x).let { if (it.isNaN()) 0.0 else it }
        return JsonArray(out.values.map { Js.assign(it) }.sortedBy(::sortKey))
    }

    // ---------------------------------------------------------------------------------------
    // monthlyBackups (:2194-2198)
    // ---------------------------------------------------------------------------------------

    private fun monthlyBackups(l: JsonElement?, r: JsonElement?): JsonArray {
        val seen = LinkedHashMap<Any, JsonElement>()
        for (e in spread(Js.orEmptyArr(l)) + spread(Js.orEmptyArr(r))) seen.putIfAbsent(Js.mapKey(e), e)
        // Array.prototype.sort default: by String(x), UTF-16 code units; stable.
        return JsonArray(seen.values.sortedWith { a, b -> Js.jsString(a).compareTo(Js.jsString(b)) })
    }

    /** `[...x]`: an array spreads, a string spreads by code point, anything else throws. */
    private fun spread(x: JsonElement): List<JsonElement> = when {
        x is JsonArray -> x
        x is JsonPrimitive && x !is JsonNull && x.isString -> {
            val out = ArrayList<JsonElement>(); var i = 0; val s = x.content
            while (i < s.length) { val cp = s.codePointAt(i); out += JsonPrimitive(String(Character.toChars(cp))); i += Character.charCount(cp) }
            out
        }
        else -> throw OptiMergeTypeError("monthlyBackups is not iterable")
    }

    // ---------------------------------------------------------------------------------------
    // char (:2201-2321)
    // ---------------------------------------------------------------------------------------

    private fun mergeChar(base: JsonObject, local: JsonObject, remote: JsonObject, mergedLastCron: JsonElement, goneAt: Double?, ctx: MergeContext, sink: ConflictSink): JsonElement {
        val b = base["char"].orEmptyObj()
        val l = local["char"].orEmptyObj()
        val r = remote["char"].orEmptyObj()
        when (CharTiebreak.oneSided(b, l, r, ctx.futureCeil, goneAt)) {
            Side.BASE -> return b
            Side.LOCAL -> return l
            Side.REMOTE -> return r
            Side.BOTH_CHANGED -> Unit
        }
        // K3: merge()'s RAW device ids (a remote without deviceId gets no accumulation).
        val acc = CharAccumulate.accumulate(b, l, r, ctx.localDev, ctx.remoteDev)
        fun over(w: JsonObject): JsonObject = if (acc != null) CharAccumulate.overlay(w, acc) else w

        val lUa = ClampPolicy.clampFutureD(l["updatedAt"], ctx.futureCeil)
        val rUa = ClampPolicy.clampFutureD(r["updatedAt"], ctx.futureCeil)
        val charId: JsonElement? = if (Js.truthy(l["id"])) l["id"] else r["id"]
        val charTitle: JsonElement? = if (Js.truthy(l["name"])) l["name"] else r["name"]
        val day: JsonElement = Js.orZeroEl(mergedLastCron)
        val throttleKey = "char:" + Js.jsString(charId)
        fun ev(winner: String, winnerDev: String?, loserDev: String?, reason: String) {
            if (!ctx.throttle.firstTime(throttleKey)) return
            sink.emit(ConflictEvent(
                kind = ConflictEvent.CONFLICT_RESOLVED, taskType = CHAR,
                winner = winner, loser = if (winner == "local") "remote" else "local",
                winnerDev = winnerDev?.let { JsonPrimitive(it) } ?: JsonNull,
                loserDev = loserDev?.let { JsonPrimitive(it) } ?: JsonNull,
                reason = reason, charId = charId, charTitle = charTitle, day = day,
            ))
        }

        if (rUa > lUa) {
            ev("remote", ctx.remoteDev, ctx.localDev, ConflictEvent.REASON_RECENCY)
            return over(r)
        }
        // The RESOLVED ids: _ld = localDeviceId, _rd = remoteDeviceId ?? first other remote.devices id.
        val ld = ctx.localDev
        val rd = ctx.remoteDev ?: firstOtherId(remote["devices"], ld)
        if (lUa == rUa && rd != null && ld != rd) {
            val remoteWins = rd > ld
            ev(if (remoteWins) "remote" else "local", if (remoteWins) rd else ld, if (remoteWins) ld else rd, ConflictEvent.REASON_DEVICE_ID)
            return over(if (remoteWins) r else l)
        }
        ev("local", ld, rd, if (lUa > rUa) ConflictEvent.REASON_RECENCY else ConflictEvent.REASON_UNRESOLVED)
        return over(l)
    }

    // ---------------------------------------------------------------------------------------

    companion object {
        /** sync.js TOMBSTONE_MAX_AGE_MS (:2162): 180 days. [DEFERRED_OPEN_QUESTION] a device offline >180 d may resurrect. */
        const val TOMBSTONE_MAX_AGE_MS: Double = 180.0 * 86_400_000.0

        /** sync.js `dayStampOf(ms)` (:967) in [zone]: local `y*10000 + m*100 + d`, 0 for a falsy ms. */
        fun dayStampOf(ms: Long, zone: ZoneId): DayStamp = toDay(dayStampOfD(JsonPrimitive(ms), zone))

        /** JS: `if(!ms) return 0; const d = new Date(ms); ...` -- NaN for an Invalid Date. */
        internal fun dayStampOfD(ms: JsonElement?, zone: ZoneId): Double {
            if (!Js.truthy(ms)) return 0.0
            // [DEFERRED_OPEN_QUESTION] a string ms would go through Date.parse in JS; treated as Invalid Date.
            if (ms !is JsonPrimitive || (ms.isString)) return Double.NaN
            val v = Js.number(ms)
            if (v.isNaN() || v.isInfinite() || Math.abs(v) > 8.64e15) return Double.NaN
            val t = if (v < 0) Math.ceil(v) else Math.floor(v) // TimeClip: ToIntegerOrInfinity
            val z = Instant.ofEpochMilli(t.toLong()).atZone(zone)
            return (z.year * 10000 + z.monthValue * 100 + z.dayOfMonth).toDouble()
        }

        private fun toDay(d: Double): Int = if (d.isNaN()) 0 else d.toInt()

        private val EMPTY = JsonObject(emptyMap())
        private val DAILY = JsonPrimitive("daily")
        private val CHAR = JsonPrimitive("char")
        private val TRUE = JsonPrimitive(true)
        private val FALSE = JsonPrimitive(false)

        /** `x || {}` for a value whose fields are then read (a non-object yields only undefined fields). */
        private fun JsonElement?.orEmptyObj(): JsonObject = this as? JsonObject ?: EMPTY
    }
}
