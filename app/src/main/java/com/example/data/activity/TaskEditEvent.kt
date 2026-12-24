package com.example.data.activity

import com.example.data.attachments.AttachmentActivity
import com.example.data.attachments.AttachmentDelta
import com.example.data.local.Converters
import com.example.data.local.entities.ChecklistItem
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.CanonicalJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * CR-KT-016: the task editor's `edit` event, Opti saveTask (027e371 app.js:6957-6982).
 *
 * `orig` = the task when the editor opened (Opti `_base`), `edit` = the editor's copy (Opti `EDIT`).
 * [changes] item order: title, notes, difficulty (each `{field,from,to}`), checklist
 * `{field,items}` by id, schedule (`JSON.stringify(repeat||[])` differs), reminders (JSON
 * differs), attachments `{field,added,removed}` (CR-PWA-003), counter. The stored event is
 * `{kind:'edit', taskType, taskId, taskTitle}` + [payload] (`changes`). Older versions also
 * wrote a `counter` object with amounts; a corrected counter gives and takes nothing now.
 * No event when [changes] is empty.
 */
object TaskEditEvent {
    private val converters by lazy { Converters() }

    fun changes(
        orig: TaskEntity,
        edit: TaskEntity,
        attachments: AttachmentDelta = AttachmentDelta.NONE,
        counterChanged: Boolean = false,
    ): List<JsonObject> {
        val ch = mutableListOf<JsonObject>()
        if (orig.title != edit.title) ch += fromTo("title", orig.title, edit.title)
        if (orig.notes != edit.notes) ch += fromTo("notes", orig.notes, edit.notes)
        if (orig.difficulty != edit.difficulty) ch += fromTo("difficulty", orig.difficulty, edit.difficulty)
        val oc = orig.checklist
        val ec = edit.checklist
        val items = mutableListOf<JsonObject>()
        // by id, not by place: taking one out or moving one is not a change of all those after it
        val left = ArrayList<ChecklistItem?>(oc)
        ec.forEachIndexed { i, e ->
            var k = if (e.id.isEmpty()) -1 else left.indexOfFirst { it != null && it.id == e.id }
            val same = left.getOrNull(i)
            if (k < 0 && same != null && (e.id.isEmpty() || same.id.isEmpty())) k = i // old subtasks without an id
            val o = if (k < 0) null else left[k]
            if (k >= 0) left[k] = null
            if (o == null) items += obj("type" to s("added"), "to" to s(e.text))
            else if (o.text != e.text) items += obj("type" to s("changed"), "from" to s(o.text), "to" to s(e.text))
            else if (o.done != e.done) items += obj("type" to s("toggled"), "to" to s(e.text), "done" to JsonPrimitive(e.done))
        }
        left.forEach { o -> if (o != null) items += obj("type" to s("removed"), "from" to s(o.text)) }
        if (items.isNotEmpty()) ch += obj("field" to s("checklist"), "items" to JsonArray(items))
        if (repeatJson(orig) != repeatJson(edit)) ch += obj("field" to s("schedule"))
        if (remindersJson(orig) != remindersJson(edit)) ch += obj("field" to s("reminders"))
        AttachmentActivity.changeItem(attachments)?.let { ch += it }
        if (counterChanged) ch += obj("field" to s("counter"))
        return ch
    }

    /** `{"changes":[...]}`; null when [changes] is empty. */
    fun payload(changes: List<JsonObject>): String? {
        if (changes.isEmpty()) return null
        return CanonicalJson.stringify(buildJsonObject {
            put("changes", JsonArray(changes))
        })
    }

    // `JSON.stringify(t.repeat || [])`.
    private fun repeatJson(t: TaskEntity): String =
        CanonicalJson.stringify(JsonArray((t.repeat ?: emptyList()).map { JsonPrimitive(it) }))

    // `JSON.stringify(t.reminders || [])`, on the wire shape (Converters writes the stored key order).
    private fun remindersJson(t: TaskEntity): String {
        val raw = converters.fromReminderSpecList(t.reminders ?: emptyList()) ?: "[]"
        return CanonicalJson.stringify(Json.parseToJsonElement(raw))
    }

    private fun s(v: String) = JsonPrimitive(v)
    private fun obj(vararg kv: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(linkedMapOf(*kv))
    private fun fromTo(field: String, from: String, to: String) = obj("field" to s(field), "from" to s(from), "to" to s(to))
}
