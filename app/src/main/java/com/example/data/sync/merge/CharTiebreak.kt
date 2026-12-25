package com.example.data.sync.merge

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * WP-8.4 -- sync.js char arbitration, ported exactly (plan D-row O2: the K4 tiebreak follows
 * current Opti).
 *
 * The caller composes it as sync.js :2201-2321 does:
 * ```
 * when (oneSided(b, l, r, ceil)) { BASE -> b; LOCAL -> l; REMOTE -> r
 *   BOTH_CHANGED -> { val acc = CharAccumulate.accumulate(b, l, r, localDeviceId, remoteDeviceId) // RAW (:2248)
 *                     val w = if (bothChanged(l, r, ld, rd, ceil) == REMOTE) r else l         // RESOLVED
 *                     if (acc != null) CharAccumulate.overlay(w, acc) else w } }
 * ```
 * `b`, `l`, `r` are `base.char || {}`, `local.char || {}`, `remote.char || {}`.
 *
 * The two device-id pairs DIFFER. `localDeviceId`/`remoteDeviceId` are merge()'s raw
 * parameters (`remoteDeviceId = remote.deviceId || null`, sync.js :2453, :2537), so a remote
 * with no deviceId gets NO accumulation. `ld`/`rd` are sync.js `_ld`/`_rd` (:2283-2286):
 * `_ld = localDeviceId ?? syncDeviceId()`, `_rd = remoteDeviceId ?? the first
 * remote.devices id that is not _ld ?? null`.
 */
object CharTiebreak {

    /** Id of the deletion mark that a forced fresh start leaves for the character it replaced (web: CHAR_MARK). */
    const val CHAR_MARK = "char"

    /** The field with the time of the last rebirth. No Room column: it stays in `extraJson`, which older versions keep too. */
    const val REBORN = "reborn"
    private const val MAX_TIME = 8.64e15

    /**
     * sync.js :2222-2240: the F5 stale-default guard (an UNTOUCHED default character always
     * yields to a real one), the changed-since-base test, and the one-sided recency guard.
     * The one-sided guard reads remote's RAW `updatedAt` ("Site 4 of 4 -- never clamp"): clamping
     * would discard remote's only real edit. The unchanged LOCAL side is clamped (CR-PWA-005, F21):
     * its stamp from a clock that was ahead threw away every later gain of the other devices.
     *
     * The class of the last rebirth holds whichever side wins: see [lastBorn] and [born].
     *
     * [goneAt] is the time of the [CHAR_MARK] deletion mark: a real character that is not newer yields
     * to the fresh one (somebody started again and pushed that on purpose).
     *
     * @return [Side.BASE], [Side.LOCAL] or [Side.REMOTE]; [Side.BOTH_CHANGED] when both sides
     *   changed, in which case the caller must use [bothChanged] (and [CharAccumulate]).
     */
    fun oneSided(base: JsonObject, local: JsonObject, remote: JsonObject, futureCeil: Long, goneAt: Double? = null): Side {
        fun gone(c: JsonObject) = gone(c, goneAt)
        val lU = untouched(local)
        val rU = untouched(remote)
        if (lU && !rU) return if (gone(remote)) Side.LOCAL else Side.REMOTE
        if (rU && !lU) return if (gone(local)) Side.REMOTE else Side.LOCAL
        val localChanged = !Js.deepEqual(local, base)
        val remoteChanged = !Js.deepEqual(remote, base)
        if (!localChanged && !remoteChanged) return Side.BASE
        if (localChanged && !remoteChanged) return Side.LOCAL
        if (!localChanged && remoteChanged) {
            // GUARD (recency): accept remote only if it is not OLDER than local.
            // A rebirth over there holds also when the clock here was ahead.
            return if (lastBorn(local, remote, goneAt) === remote || Js.num(remote["updatedAt"]) >= ClampPolicy.clampFutureD(local["updatedAt"], futureCeil)) Side.REMOTE else Side.LOCAL
        }
        return Side.BOTH_CHANGED
    }

    private fun gone(c: JsonObject, goneAt: Double?) = goneAt != null && goneAt >= Js.num(c["updatedAt"])

    /**
     * The side that was reborn later, null when both know the same. A device that did not know of it yet, or an
     * older version that dropped the mark, does not bring the old class back.
     */
    fun lastBorn(local: JsonObject, remote: JsonObject, goneAt: Double?): JsonObject? {
        val l = if (gone(local, goneAt)) 0L else reborn(local)
        val r = if (gone(remote, goneAt)) 0L else reborn(remote)
        return if (l > r) local else if (r > l) remote else null
    }

    /**
     * sync.js :2266-2320 (K4): clamp each side ONCE; remote wins only if strictly newer; the
     * device-id tiebreak (higher id string wins, on both devices) fires ONLY on an exact
     * clamped tie with a usable, distinct remote id; otherwise local (strictly newer, or the F2
     * local bias on an unresolved tie).
     *
     * @param lDev sync.js `_ld` (merge's localDeviceId, else syncDeviceId()).
     * @param rDev sync.js `_rd` (merge's remoteDeviceId, else the first remote.devices id that
     *   is not `_ld`, else null). Resolving that fallback is the merge core's job.
     */
    fun bothChanged(l: JsonObject, r: JsonObject, lDev: String, rDev: String?, futureCeil: Long): Side {
        val lUa = ClampPolicy.clampFutureD(l["updatedAt"], futureCeil)
        val rUa = ClampPolicy.clampFutureD(r["updatedAt"], futureCeil)
        if (rUa > lUa) return Side.REMOTE
        if (lUa == rUa && rDev != null && lDev != rDev) return if (rDev > lDev) Side.REMOTE else Side.LOCAL
        return Side.LOCAL
    }

    /** sync.js `_charReborn`: the time of the character's last rebirth (RpgEngine.rebirth), 0 = never. */
    fun reborn(c: JsonObject?): Long {
        val at = (c?.get(REBORN) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return 0
        return if (at > 0 && at <= MAX_TIME && at % 1.0 == 0.0) at.toLong() else 0
    }

    /** [c] with the class of [last], the side that was reborn later (null: neither). */
    fun born(c: JsonObject, last: JsonObject?): JsonObject =
        if (last == null || c === last) c else JsonObject(c + listOf("cls", REBORN).mapNotNull { k -> last[k]?.let { k to it } })

    /** sync.js :2222-2223 `untouched`. */
    internal fun untouched(c: JsonObject): Boolean =
        reborn(c) == 0L && Js.num(c["lvl"]) <= 1 && Js.num(c["xp"]) <= 0 && Js.num(c["gold"]) <= 0 &&
            (Js.num(c["maxHp"]).takeIf { it != 0.0 } ?: 50.0) <= 50
}
