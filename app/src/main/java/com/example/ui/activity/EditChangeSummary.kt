package com.example.ui.activity

import com.example.text.trKey
import com.example.text.tr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Opti feed `edit` row summary (app.js renderEventDetail `_summ`, 2296612): one part per
 * `changes` item, joined by ", ". Parts: `title: from→to`, `difficulty: from→to` (when `from` is
 * set), `notes`, `subtasks`, `images +N −M` (CR-PWA-003; U+2212 minus; a zero side is left out),
 * otherwise the raw field name. Empty when the payload has no `changes` array.
 *
 * CR-KT-016: [details] = the `_detail` rows under the summary (Opti 027e371 app.js:5279-5293):
 * `notes: <diff>` when the item has `from` or `to`, and `subtasks:` followed by one `• ` row per
 * item (changed / added / removed as a diff, toggled as `checked|unchecked <text>`). A diff is
 * Opti `_evDiffText`: `new → to` (no from), `from → removed` (no to), else `from → to`.
 */
object EditChangeSummary {
    fun parts(payloadJson: String?): List<String> {
        val changes = changesOf(payloadJson) ?: return emptyList()
        return changes.mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val field = c.str("field")
            when {
                field == "title" && c.isSet("from") -> tr("title: {from}→{to}", "from" to c.str("from"), "to" to c.str("to"))
                field == "difficulty" && c.isSet("from") -> tr("difficulty: {from}→{to}", "from" to difficulty(c.str("from")), "to" to difficulty(c.str("to")))
                field == "notes" -> tr("notes")
                field == "checklist" -> tr("subtasks")
                field == "attachments" -> {
                    val a = c.int("added")
                    val r = c.int("removed")
                    tr("images") + (if (a != 0) " +$a" else "") + (if (r != 0) " −$r" else "")
                }
                else -> FIELDS[field]?.let { tr(it) } ?: field
            }
        }
    }

    fun text(payloadJson: String?): String = parts(payloadJson).joinToString(", ")

    /** How a detail span is drawn (Opti's inline styles). */
    enum class Style { LABEL, PLAIN, FROM, TO, NEW, REMOVED, CHECK, ITEM }

    data class Span(val text: String, val style: Style)

    /** One detail row; [indent] = a subtask row (Opti `padding-left:8px`). */
    data class DetailLine(val spans: List<Span>, val indent: Boolean = false) {
        val plain: String get() = spans.joinToString("") { it.text }
    }

    fun details(payloadJson: String?): List<DetailLine> {
        val changes = changesOf(payloadJson) ?: return emptyList()
        val out = mutableListOf<DetailLine>()
        changes.forEach { el ->
            val c = el as? JsonObject ?: return@forEach
            when (c.str("field")) {
                "notes" -> if (c.isSet("from") || c.isSet("to")) {
                    out += DetailLine(listOf(Span(tr("notes:"), Style.LABEL), Span(" ", Style.PLAIN)) + diff(c.opt("from"), c.opt("to")))
                }
                "checklist" -> {
                    val items = c["items"] as? JsonArray
                    if (items != null && items.isNotEmpty()) {
                        out += DetailLine(listOf(Span(tr("subtasks:"), Style.LABEL)))
                        items.forEach { iel ->
                            val it = iel as? JsonObject ?: return@forEach
                            val bullet = Span("• ", Style.PLAIN)
                            when (it.str("type")) {
                                "changed" -> out += DetailLine(listOf(bullet) + diff(it.opt("from"), it.opt("to")), indent = true)
                                "added" -> out += DetailLine(listOf(bullet) + diff(null, it.opt("to")), indent = true)
                                "removed" -> out += DetailLine(listOf(bullet) + diff(it.opt("from"), null), indent = true)
                                "toggled" -> out += DetailLine(listOf(
                                    bullet,
                                    Span(if (it.truthy("done")) tr("change|checked") else tr("change|unchecked"), Style.CHECK),
                                    Span(" ", Style.PLAIN),
                                    Span(it.opt("to") ?: "", Style.ITEM),
                                ), indent = true)
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    /** A stored difficulty as shown; anything else stays as it is. */
    private fun difficulty(value: String): String =
        DIFFICULTIES[value]?.let { tr(it) } ?: value

    private val DIFFICULTIES = mapOf("trivial" to trKey("change|trivial"), "easy" to trKey("change|easy"), "medium" to trKey("change|medium"), "hard" to trKey("change|hard"), "log" to trKey("difficulty|log"))

    /** Stored field names without a value, as shown. */
    private val FIELDS = mapOf(
        "title" to trKey("field|title"), "difficulty" to trKey("field|difficulty"), "counter" to trKey("field|counter"),
        "reminders" to trKey("field|reminders"), "schedule" to trKey("field|schedule"),
    )

    // Opti `_evDiffText(from, to)` (app.js:5054-5063).
    private fun diff(from: String?, to: String?): List<Span> {
        val hasFrom = !from.isNullOrEmpty()
        val hasTo = !to.isNullOrEmpty()
        val arrow = Span(" → ", Style.PLAIN)
        return when {
            !hasFrom && hasTo -> listOf(Span(tr("change|new"), Style.NEW), arrow, Span(to!!, Style.TO))
            hasFrom && !hasTo -> listOf(Span(from!!, Style.FROM), arrow, Span(tr("change|removed"), Style.REMOVED))
            else -> listOf(Span(from ?: "", Style.FROM), arrow, Span(to ?: "", Style.TO))
        }
    }

    private fun changesOf(payloadJson: String?): JsonArray? = payloadJson?.let { p ->
        runCatching { (Json.parseToJsonElement(p) as? JsonObject)?.get("changes") as? JsonArray }.getOrNull()
    }

    // JS `String(x)` of a present, non-null value; null for absent / null.
    private fun JsonObject.opt(k: String): String? = if (isSet(k)) str(k) else null

    // JS truthiness of a primitive.
    private fun JsonObject.truthy(k: String): Boolean {
        val v = this[k] as? JsonPrimitive ?: return false
        if (v is JsonNull) return false
        if (v.isString) return v.content.isNotEmpty()
        return v.content != "false" && v.content != "0" && v.content != "-0" && v.content != "NaN"
    }

    // JS `c.from != null`: present and not null.
    private fun JsonObject.isSet(k: String) = this[k] != null && this[k] !is JsonNull

    // JS string concatenation of a primitive (`'' + x`); null/undefined print as JS does.
    private fun JsonObject.str(k: String): String = when (val v = this[k]) {
        null -> "undefined"
        is JsonNull -> "null"
        is JsonPrimitive -> v.content
        else -> v.toString()
    }

    // JS `+c.added || 0`.
    private fun JsonObject.int(k: String): Int =
        ((this[k] as? JsonPrimitive)?.let { if (it.isString) it.content.toDoubleOrNull() else it.doubleOrNull } ?: 0.0)
            .takeIf { !it.isNaN() }?.toInt() ?: 0
}
