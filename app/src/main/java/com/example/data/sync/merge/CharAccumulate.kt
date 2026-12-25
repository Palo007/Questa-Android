package com.example.data.sync.merge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * WP-8.4 -- sync.js K3 + F1 char earnings accumulate (:1656-1834), ported exactly.
 *
 * The accumulating quantities are TOTAL xp (re-levelled afterwards), gold and mp. Both sides'
 * deltas are measured from the base.
 *
 * CR-PWA-005 (2026-12-23): `char.abs[deviceId] = {ua, xp, gold, mp}` is still WRITTEN for devices
 * with an older version, but no longer read. Spending or un-ticking never lowered it, so an old
 * high value was subtracted later and gold fell to 0. The round now keeps the base right instead
 * (SyncManager.mergeAndApply).
 */
object CharAccumulate {

    /**
     * sync.js `_charAccumulate` (:1783-1833). Returns null ("not applicable" -> plain LWW) when
     * a precondition fails: empty/absent base, a non-canonical level on any side, device ids
     * missing or equal, or no numeric delta.
     *
     * `localDev`/`remoteDev` are nullable (widened from the card's `String`) because Opti's
     * precondition 3 is defined on a null id; any String argument is accepted unchanged.
     */
    fun accumulate(base: JsonObject?, local: JsonObject, remote: JsonObject, localDev: String?, remoteDev: String?): AccResult? {
        if (base == null || base.isEmpty()) return null
        if (!canonical(base) || !canonical(local) || !canonical(remote)) return null
        if (localDev == null || remoteDev == null || localDev == remoteDev) return null

        var bT = totals(base); val lT = totals(local); val rT = totals(remote)
        // F22: each side is tested, not the sum. +30 here and -30 there is a conflict too.
        if (lT == bT && rT == bT) return null

        // Both sides were reborn since the base: its XP is gone on both, so it must not be taken off twice.
        // The same rebirth on both: what they have in common is not added twice either.
        val bornB = CharTiebreak.reborn(base); val bornL = CharTiebreak.reborn(local); val bornR = CharTiebreak.reborn(remote)
        if (bornL > bornB && bornR > bornB) bT = bT.copy(xp = if (bornL == bornR) minOf(lT.xp, rT.xp) else 0.0)

        var totXp = maxOf(0.0, bT.xp + (lT.xp - bT.xp) + (rT.xp - bT.xp))
        val gold = maxOf(0.0, bT.gold + (lT.gold - bT.gold) + (rT.gold - bT.gold))
        var mp = maxOf(0.0, bT.mp + (lT.mp - bT.mp) + (rT.mp - bT.mp))
        // Earnings-only safety floor; gold is spendable and never floored (:1809-1816).
        val lostGround = (lT.xp < bT.xp) || (rT.xp < bT.xp) || (lT.mp < bT.mp) || (rT.mp < bT.mp)
        if (!lostGround) { totXp = maxOf(totXp, lT.xp, rT.xp); mp = maxOf(mp, lT.mp, rT.mp) }
        val (lvl, xp) = fromTotalXp(totXp)

        // abs: each participant writes its own totals verbatim.
        val absJson = LinkedHashMap<String, JsonElement>()
        absJson[localDev] = absOf(local, lT)
        absJson[remoteDev] = absOf(remote, rT)
        return AccResult(lvl = lvl, xp = xp, gold = toFixed2(gold), mp = mp, abs = Js.jsObject(absJson))
    }

    /** sync.js `_charOver` (:1834): `Object.assign({}, winner, acc)`. */
    fun overlay(winner: JsonObject, acc: AccResult): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(winner)
        out["lvl"] = Js.jsonNum(acc.lvl.toDouble())
        out["xp"] = Js.jsonNum(acc.xp)
        out["gold"] = Js.jsonNum(acc.gold)
        out["mp"] = Js.jsonNum(acc.mp)
        out["abs"] = acc.abs
        return Js.jsObject(out)
    }

    // ---------------------------------------------------------------------------------------

    /** sync.js _XP_LVL_CAP (:1671): loop bound only. */
    private const val XP_LVL_CAP = 9999

    internal data class Totals(val xp: Double, val gold: Double, val mp: Double)
    private fun absOf(side: JsonObject, t: Totals): JsonObject = JsonObject(linkedMapOf(
        "ua" to Js.jsonNum(ClampPolicy.uaRawD(side)), "xp" to Js.jsonNum(t.xp), "gold" to Js.jsonNum(t.gold), "mp" to Js.jsonNum(t.mp)))

    /** `_xpNeed` (:1667) == app.js `xpToLevel` (:2210): `Math.round(0.25 l^2 + 10 l + 139.75)`. */
    internal fun xpNeed(lvl: Int): Double = Math.floor(0.25 * lvl * lvl + 10.0 * lvl + 139.75 + 0.5)

    private fun lvlOf(c: JsonObject): Int {
        val v = Js.num(c["lvl"]).takeIf { it != 0.0 } ?: 1.0
        val f = Math.floor(v)
        return if (f < 1.0) 1 else if (f > Int.MAX_VALUE) Int.MAX_VALUE else f.toInt()
    }

    /** `_charTotalXp` (:1677-1682). */
    internal fun totalXp(c: JsonObject): Double {
        val lvl = lvlOf(c)
        var tot = maxOf(0.0, Js.num(c["xp"]))
        var k = 1
        while (k < lvl && k <= XP_LVL_CAP) { tot += xpNeed(k); k++ }
        return tot
    }

    /** `_charFromTotalXp` (:1684-1688), gainXp's own `>=` boundary. */
    internal fun fromTotalXp(total: Double): Pair<Int, Double> {
        var rem = maxOf(0.0, Js.orZero(total))
        var lvl = 1
        var need = xpNeed(1)
        while (rem >= need && lvl <= XP_LVL_CAP) { rem -= need; lvl++; need = xpNeed(lvl) }
        return lvl to rem
    }

    /** `_charCanonical` (:1692-1695). */
    private fun canonical(c: JsonObject): Boolean = maxOf(0.0, Js.num(c["xp"])) < xpNeed(lvlOf(c))

    /** `_charTotals` (:1696-1698). */
    private fun totals(c: JsonObject) = Totals(totalXp(c), maxOf(0.0, Js.num(c["gold"])), maxOf(0.0, Js.num(c["mp"])))

    /**
     * `+gold.toFixed(2)`: Number.prototype.toFixed rounds the EXACT binary value, taking the
     * larger candidate on an exact tie (HALF_UP for the non-negative gold here), and `+` re-parses.
     */
    private fun toFixed2(v: Double): Double {
        if (v.isNaN() || v.isInfinite() || kotlin.math.abs(v) >= 1e21) return v
        return BigDecimal(v).setScale(2, RoundingMode.HALF_UP).toPlainString().toDouble()
    }
}
