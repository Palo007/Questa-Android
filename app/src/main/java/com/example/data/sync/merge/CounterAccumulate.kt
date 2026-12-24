package com.example.data.sync.merge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * WP-8.4 -- sync.js habit period counters (K3b + cResetOn markers + cAbs watermark + F1),
 * :1835-2023, ported exactly.
 *
 * Applied by the merge core in mergeCollection's BOTH-CHANGED arm only, AFTER the checklist
 * splice, on the arbitration winner (sync.js :1504-1510). Gated on field presence (a numeric
 * `cUp`/`cDown` on either side), never on task `type`.
 *
 * CR-PWA-005 (2026-12-23): both sides are measured from the base. `cAbs` is still written for
 * devices with an older version, but no longer read, see [CharAccumulate].
 */
object CounterAccumulate {

    /**
     * sync.js `_accumCounters(b, l, r, winner, localDeviceId, remoteDeviceId)` (:1959-2023).
     *
     * @param localDev / remoteDev nullable (widened from the card's `String`): Opti degrades to
     *   the shared-base arithmetic and writes no `cAbs` when either id is missing or they are
     *   equal (:1972-1976). Any String argument is accepted unchanged.
     * @param localToday `dayStampOf(Date.now())` for the future-`cResetOn` guard (:1990-2001);
     *   added to the card's signature because the guard cannot run without it and D18 forbids
     *   a clock read here. Pass [MergeContext.localToday].
     * @return [winner] itself when neither side carries counters, else a copy with the
     *   `cUp`/`cDown`/`cResetOn`/`cAbs` patch applied (`Object.assign({}, winner, patch)`).
     */
    fun accumulate(
        base: JsonObject?,
        local: JsonObject,
        remote: JsonObject,
        winner: JsonObject,
        localDev: String?,
        remoteDev: String?,
        localToday: Int,
    ): JsonObject {
        val hU = Js.isNumber(local["cUp"]) || Js.isNumber(remote["cUp"])
        val hD = Js.isNumber(local["cDown"]) || Js.isNumber(remote["cDown"])
        if (!hU && !hD) return winner

        // Markers are only trustworthy once the BASE carries one (:1965-1970).
        val useMarkers = Js.orZero(Js.number(base?.get("cResetOn"))) > 0
        val lReset: Boolean? = if (useMarkers) didReset(local, base) else null
        val rReset: Boolean? = if (useMarkers) didReset(remote, base) else null

        val idsOk = localDev != null && remoteDev != null && localDev != remoteDev
        val patch = LinkedHashMap<String, JsonElement>()
        fun count(key: String): JsonElement = Js.jsonNum(
            // F35: without a base both sides hold copies of the same count (a second device set up
            // from a backup). The higher one is right, the sum doubles it.
            if (base == null) maxOf(0.0, Js.num(local[key]), Js.num(remote[key]))
            else accumCounter(base[key], local[key], remote[key], lReset, rReset))
        if (hU) patch["cUp"] = count("cUp")
        if (hD) patch["cDown"] = count("cDown")

        // Newest reset stamp forward, dropping one in THIS device's future first (:1988-2003).
        val lRes = Js.num(local["cResetOn"])
        val rRes = Js.num(remote["cResetOn"])
        val today = localToday.toDouble()
        val newest = maxOf(if (lRes > today) 0.0 else lRes, if (rRes > today) 0.0 else rRes)
        val bRes = Js.num(base?.get("cResetOn"))
        if (newest > 0) patch["cResetOn"] = Js.jsonNum(newest)
        else if (bRes != 0.0) patch["cResetOn"] = Js.jsonNum(bRes)

        if (idsOk) patch["cAbs"] = Js.jsObject(linkedMapOf<String, JsonElement>(localDev!! to cAbsOf(local), remoteDev!! to cAbsOf(remote)))

        val out = LinkedHashMap<String, JsonElement>(winner)
        out.putAll(patch)
        return Js.jsObject(out)
    }

    // ---------------------------------------------------------------------------------------

    private fun cAbsOf(t: JsonObject): JsonObject = JsonObject(linkedMapOf("ua" to Js.jsonNum(ClampPolicy.uaRawD(t)),
        "cUp" to Js.jsonNum(maxOf(0.0, Js.num(t["cUp"]))), "cDown" to Js.jsonNum(maxOf(0.0, Js.num(t["cDown"])))))

    /** `_counterDidReset` (:1847-1849). */
    private fun didReset(side: JsonObject, base: JsonObject?): Boolean =
        Js.num(side["cResetOn"]) > Js.num(base?.get("cResetOn"))

    /** `_accumCounter` (:1917-1958). `lReset`/`rReset` null = legacy heuristic. */
    private fun accumCounter(bv: JsonElement?, lv: JsonElement?, rv: JsonElement?, lReset: Boolean?, rReset: Boolean?): Double {
        val b = maxOf(0.0, Js.num(bv)); val l = maxOf(0.0, Js.num(lv)); val r = maxOf(0.0, Js.num(rv))
        if (lReset == null || rReset == null) {
            if (l < b && r < b) return maxOf(l + r, l, r) // both restarted from 0
            return maxOf(b + maxOf(0.0, l - b) + maxOf(0.0, r - b), l, r)
        }
        // F23: only one side has started the new period: its count is the new period's, and the
        // taps of the other side belong to the old one, whatever the order of the syncs.
        if (lReset != rReset) return if (lReset) l else r
        return if (lReset) l + r else maxOf(0.0, l + r - b)
    }
}
