package com.example.data.sync

import com.example.data.sync.merge.CharTiebreak
import com.example.data.sync.merge.Js
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Makes an import hold. Port of the PWA's `_ioStampImported` (app.js, 01b86f6).
 *
 * Restored records keep their old stamps, so the next sync would take the newer (unwanted) copies
 * from Dropbox and undo the import. What came from the file is therefore stamped as edited now.
 * Records that are missing in the file are kept: sync would bring them back anyway, except those
 * that were never uploaded.
 *
 * Without Dropbox only records that were deleted here are stamped. Everything else keeps the stamp
 * of the file, or an old backup would beat newer data when Dropbox is connected later.
 */
internal object ImportStamper {

    private val TASK_SECTIONS = mapOf("habit" to Section.HABITS, "daily" to Section.DAILIES, "todo" to Section.TODOS)

    /** [live] is the state before the import, [next] the one after it; both as [ExportSections.subsetOf] gives them. */
    fun stamp(live: JsonObject, next: JsonObject, keys: Collection<Section>, mode: ImportMode, connected: Boolean, now: () -> Long): JsonObject {
        val wins = connected && mode == ImportMode.REPLACE // the backup has to win on the other devices too
        val out = LinkedHashMap<String, JsonElement>(next)

        // One deletion mark per id, the newest. A full Replace would drop the ones of this device.
        val gone = LinkedHashMap<String, Double>()
        for (d in rows(live["deletions"]) + rows(next["deletions"])) {
            val id = idOf(d) ?: continue
            gone[id] = maxOf(gone[id] ?: 0.0, Js.num(d["at"]))
        }
        out["deletions"] = JsonArray(gone.map { (id, at) ->
            buildJsonObject { put("id", JsonPrimitive(id)); put("at", JsonPrimitive(at.toLong())) }
        })
        fun deleted(r: JsonObject) = gone[idOf(r)]?.let { it >= Js.num(r["updatedAt"]) } == true

        /** [norm]: both sides go through the same parse and build, so only real differences count. */
        fun list(was: JsonElement?, new: JsonElement?, newestFirst: Boolean = false, picked: (JsonObject) -> Boolean = { true }, norm: (JsonObject) -> JsonObject): JsonArray {
            val mine = rows(was).filter(picked).map(::dated)
            val old = mine.associateBy { idOf(it) }
            val all = (new as? JsonArray).orEmpty().map { if (it is JsonObject && picked(it)) dated(it) else it }
            val stamped = all.map { e ->
                if (e !is JsonObject || !picked(e)) return@map e
                val changed = wins && old[idOf(e)].let { it == null || !StableJson.deepEqual(norm(it), norm(e)) }
                if (changed || deleted(e)) JsonObject(e + ("updatedAt" to JsonPrimitive(now()))) else e
            }
            if (!wins) return JsonArray(stamped)
            val have = rows(JsonArray(all)).map { idOf(it) }.toSet()
            val missing = mine.filter { idOf(it) !in have && !deleted(it) }
            return JsonArray(if (newestFirst) missing + stamped else stamped + missing)
        }

        // New tasks stand at the top of the list, so the kept ones go back there.
        out["tasks"] = list(live["tasks"], next["tasks"], newestFirst = true,
            picked = { TASK_SECTIONS[(it["type"] as? JsonPrimitive)?.contentOrNull] in keys },
            norm = { SerializationEngine.buildTaskJson(SerializationEngine.parseTaskEntity(it)) })
        if (Section.REWARDS in keys) out["rewards"] = list(live["rewards"], next["rewards"]) {
            SerializationEngine.buildRewardJson(SerializationEngine.parseRewardEntity(it))
        }
        if (Section.TAGS in keys) out["tags"] = list(live["tags"], next["tags"]) {
            SerializationEngine.buildTagJson(SerializationEngine.parseTagEntity(it))
        }
        if (Section.PREFS in keys) {
            val was = live["an"] as? JsonObject
            val an = LinkedHashMap<String, JsonElement>(next["an"] as? JsonObject ?: JsonObject(emptyMap()))
            an["views"] = list(was?.get("views"), an["views"]) { SerializationEngine.buildViewJson(SerializationEngine.parseViewEntity(it)) }
            an["metrics"] = list(was?.get("metrics"), an["metrics"]) { it }
            out["an"] = JsonObject(an)
            val pause = next["pause"] as? JsonObject
            val wasPaused = Js.truthy((live["pause"] as? JsonObject)?.get("paused"))
            if (wins && pause != null && Js.truthy(pause["paused"]) != wasPaused) { // merged by its own stamp
                out["pause"] = JsonObject(pause + ("at" to JsonPrimitive(now())))
            }
        }
        if (Section.CHAR in keys) (next["char"] as? JsonObject)?.let {
            val goneAt = gone[CharTiebreak.CHAR_MARK]
            // Newer than the mark: that can be ahead of this clock.
            if (wins || (goneAt != null && goneAt >= Js.num(it["updatedAt"]))) {
                val c = JsonObject(it + ("updatedAt" to JsonPrimitive(maxOf(now(), (goneAt ?: 0.0).toLong() + 1))))
                out["char"] = if (wins) laterThan(live["char"], c, now) else c
            }
        }
        return JsonObject(out)
    }

    /** Very old records have no updatedAt; the PWA's migrate() takes createdAt. */
    private fun dated(r: JsonObject): JsonObject =
        if (Js.truthy(r["updatedAt"]) || !Js.truthy(r["createdAt"])) r else JsonObject(r + ("updatedAt" to r.getValue("createdAt")))
}

/**
 * F73: a forced state has to hold. The other devices have newer stamps for what was pushed away, and
 * their next ordinary sync brought it back. So what differs from Dropbox counts as edited now, and
 * what only Dropbox has as deleted now. What another device edits after this still wins.
 *
 * [stamp] makes the state to upload, this device gets the stamps with [keep] once Dropbox has it: a push
 * that failed must not take effect with a later sync. (Known limit, as in the web app: when only the
 * answer of the upload got lost, the push counts as failed and may hold in part, until it is repeated.)
 */
internal object ForcedStamper {

    /** [mine] is the state of this device, [was] the one it replaces (null = none, or a damaged one). */
    fun stamp(mine: JsonObject, was: JsonObject?, now: () -> Long): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(mine)
        val gone = LinkedHashMap<String, JsonObject>()
        rows(mine["deletions"]).forEach { d -> idOf(d)?.let { gone[it] = d } }
        fun mark(id: String, min: Long = 0L) {
            val at = maxOf(now(), Js.num(gone[id]?.get("at")).toLong(), min)
            gone[id] = buildJsonObject { put("id", JsonPrimitive(id)); put("at", JsonPrimitive(at)) }
        }
        fun list(new: JsonElement?, old: JsonElement?): JsonArray {
            val there = rows(old).associateBy { idOf(it) }
            val here = rows(new).map { idOf(it) }.toSet()
            for (id in there.keys) if (id != null && id !in here) mark(id)
            return JsonArray(rows(new).map { if (same(it, there[idOf(it)])) it else JsonObject(it + ("updatedAt" to JsonPrimitive(now()))) })
        }
        for (k in listOf("tasks", "rewards", "tags")) out[k] = list(mine[k], was?.get(k))
        (mine["an"] as? JsonObject)?.let { an ->
            val old = was?.get("an") as? JsonObject
            out["an"] = JsonObject(an + listOf("views", "metrics").associateWith { list(an[it], old?.get(it)) })
        }
        (mine["char"] as? JsonObject)?.let {
            val old = was?.get("char") as? JsonObject
            val fresh = CharTiebreak.untouched(it)
            val changed = !same(it, old)
            // A fresh character yields to a real one in the merge, unless the real one is marked as deleted.
            // The stamp of the real one can be ahead of the clock here, the mark must not be older.
            if (changed && old != null && fresh && !CharTiebreak.untouched(old)) mark(CharTiebreak.CHAR_MARK, Js.num(old["updatedAt"]).toLong())
            // The other way round: a real character that is pushed must be newer than the mark of an earlier fresh
            // start, also when Dropbox has the same one already (from an older app version).
            val goneAt = (gone.values + rows(was?.get("deletions"))).filter { d -> idOf(d) == CharTiebreak.CHAR_MARK }
                .maxOfOrNull { d -> Js.num(d["at"]).toLong() } ?: 0L
            if (changed || (!fresh && goneAt > 0L && goneAt >= Js.num(it["updatedAt"]).toLong())) {
                val c = JsonObject(it + ("updatedAt" to JsonPrimitive(maxOf(now(), goneAt + 1))))
                out["char"] = if (changed && !fresh) laterThan(old, c, now) else c
            }
        }
        (mine["pause"] as? JsonObject)?.let {
            val old = was?.get("pause") as? JsonObject
            if (Js.truthy(it["paused"]) != Js.truthy(old?.get("paused")) || !same(it["pausedDays"], old?.get("pausedDays") ?: JsonArray(emptyList()))) {
                out["pause"] = JsonObject(it + ("at" to JsonPrimitive(now())))
            }
        }
        out["deletions"] = JsonArray(gone.values.toList())
        return JsonObject(out)
    }

    /**
     * [cur] with the stamps of [forced], the uploaded state; [sent] is that state without them. What the
     * user changed during the upload is not equal to [sent] any more and keeps its own, newer stamp.
     */
    fun keep(cur: JsonObject, sent: JsonObject, forced: JsonObject): JsonObject {
        fun list(c: JsonElement?, s: JsonElement?, f: JsonElement?): JsonArray {
            val was = rows(s).associateBy { idOf(it) }
            val new = rows(f).associateBy { idOf(it) }
            return JsonArray(rows(c).map { if (same(it, was[idOf(it)])) new[idOf(it)] ?: it else it })
        }
        val out = LinkedHashMap<String, JsonElement>(cur)
        for (k in listOf("tasks", "rewards", "tags")) out[k] = list(cur[k], sent[k], forced[k])
        (cur["an"] as? JsonObject)?.let { an ->
            val s = sent["an"] as? JsonObject
            val f = forced["an"] as? JsonObject
            out["an"] = JsonObject(an + listOf("views", "metrics").associateWith { list(an[it], s?.get(it), f?.get(it)) })
        }
        for (k in listOf("char", "pause")) if (same(cur[k], sent[k])) forced[k]?.let { out[k] = it }
        val gone = LinkedHashMap<String?, JsonObject>()
        for (d in rows(cur["deletions"]) + rows(forced["deletions"])) {
            val have = gone[idOf(d)]
            if (have == null || Js.num(d["at"]) > Js.num(have["at"])) gone[idOf(d)] = d
        }
        out["deletions"] = JsonArray(gone.values.toList())
        return JsonObject(out)
    }

    private fun same(a: JsonElement?, b: JsonElement?) = b != null && StableJson.deepEqual(a, b)
}

/** [c] from before the last rebirth of [was] counts as a newer one, or the other devices would keep that class. */
private fun laterThan(was: JsonElement?, c: JsonObject, now: () -> Long): JsonObject {
    val born = CharTiebreak.reborn(was as? JsonObject)
    return if (born > CharTiebreak.reborn(c)) JsonObject(c + (CharTiebreak.REBORN to JsonPrimitive(maxOf(now(), born + 1)))) else c
}

private fun rows(e: JsonElement?): List<JsonObject> = (e as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()

private fun idOf(r: JsonObject): String? = (r["id"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
