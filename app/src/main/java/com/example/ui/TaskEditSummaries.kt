package com.example.ui

import com.example.data.local.entities.QuickLogMode
import com.example.data.local.entities.TagEntity
import com.example.launcher.QuickLogEditorText
import com.example.reminders.ReminderEditorRules
import java.util.Calendar
import java.util.GregorianCalendar

/*
 * Option B task edit sheet: the value text on the right of each property row.
 * Pure functions, so the summaries are unit-tested without Compose. Display only: none of
 * them changes what the sheet saves.
 */

private val DAY_SHORT = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
private val MONTH_SHORT = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** Repeat quick chips (index 0 = Sunday, as `TaskEntity.repeat`). */
internal val REPEAT_EVERY_DAY: List<Boolean> = List(7) { true }
internal val REPEAT_WEEKDAYS: List<Boolean> = List(7) { it in 1..5 }
internal val REPEAT_WEEKENDS: List<Boolean> = List(7) { it == 0 || it == 6 }

/** "Every day", "Weekdays", "Weekends", "Never", or the short day names ("Mon, Wed, Fri"). */
internal fun repeatSummary(days: List<Boolean>): String {
    val week = List(7) { days.getOrElse(it) { false } }
    return when {
        week.none { it } -> "Never"
        week == REPEAT_EVERY_DAY -> "Every day"
        week == REPEAT_WEEKDAYS -> "Weekdays"
        week == REPEAT_WEEKENDS -> "Weekends"
        else -> week.indices.filter { week[it] }.joinToString(", ") { DAY_SHORT[it] }
    }
}

/** Habit buttons: which sides are on (null = on, Opti `t.up!==false`), then the counters if any is set. */
internal fun buttonsSummary(up: Boolean?, down: Boolean?, cUp: Int, cDown: Int): String {
    val upOn = up != false
    val downOn = down != false
    val sides = when {
        upOn && downOn -> "+ and −"
        upOn -> "+ only"
        downOn -> "− only"
        else -> "None"
    }
    return if (cUp > 0 || cDown > 0) "$sides · +$cUp / −$cDown" else sides
}

/** "Off", or the time; a todo adds its date ("Fri, 23 Oct, 09:00"), a habit its days when not every day. */
internal fun reminderSummary(type: String, draft: ReminderEditorRules.Draft): String {
    if (!draft.enabled) return "Off"
    val time = draft.time.ifEmpty { "09:00" }
    return when (type) {
        "todo" -> reminderDateLabel(draft.date)?.let { "$it, $time" } ?: time
        "daily" -> time
        else -> {
            val days = repeatSummary(draft.days)
            if (days == "Every day") time else "$time · $days"
        }
    }
}

/** "yyyy-MM-dd" -> "Fri, 23 Oct"; null when it does not parse. Calendar, not java.time: minSdk 24. */
internal fun reminderDateLabel(date: String): String? {
    val parts = date.split("-")
    if (parts.size != 3) return null
    val y = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    val d = parts[2].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
    val cal = GregorianCalendar(y, m - 1, d)
    val dow = cal.get(Calendar.DAY_OF_WEEK) - 1
    return "${DAY_SHORT[dow]}, $d ${MONTH_SHORT[m - 1]}"
}

internal fun imagesSummary(n: Int): String = when (n) {
    0 -> "None"
    1 -> "1 image"
    else -> "$n images"
}

/** Names of the selected tags (a token is a tag id or a legacy name), in token order; "None" if none. */
internal fun tagsSummary(selected: List<String>, available: List<TagEntity>): String {
    val names = selected.mapNotNull { token -> available.firstOrNull { it.id == token || it.name == token }?.name }.distinct()
    return if (names.isEmpty()) "None" else names.joinToString(", ")
}

internal fun difficultySummary(difficulty: String): String = when (difficulty) {
    "trivial" -> "Trivial"
    "easy" -> "Easy"
    "medium" -> "Medium"
    "hard" -> "Hard"
    "log" -> "Log"
    else -> difficulty.replaceFirstChar { it.uppercase() }
}

internal fun resetSummary(freq: String): String = when (freq) {
    "daily" -> "Daily"
    "weekly" -> "Weekly"
    "monthly" -> "Monthly"
    else -> freq.replaceFirstChar { it.uppercase() }
}

internal fun shortcutSummary(mode: QuickLogMode?): String {
    val m = mode ?: QuickLogMode.OFF
    return QuickLogEditorText.OPTIONS.firstOrNull { it.first == m }?.second ?: "Off"
}

/** The header title: "Edit habit" / "Edit daily" / "Edit to-do", or "New …" for a task not yet saved. */
internal fun editSheetTitle(type: String, isNew: Boolean): String {
    val t = when (type) {
        "habit" -> "habit"
        "daily" -> "daily"
        "todo" -> "to-do"
        else -> "task"
    }
    return if (isNew) "New $t" else "Edit $t"
}

/** Done / total checklist count for the checklist header ("2 / 5"). */
internal fun checklistCount(items: List<com.example.data.local.entities.ChecklistItem>): String =
    "${items.count { it.done }} / ${items.size}"

/**
 * Focus rule: the title is focused (keyboard opens, text selected) only when it is blank, i.e. a
 * new task or an empty title. A task that already has a title opens with the keyboard closed.
 */
internal fun shouldAutoFocusTitle(title: String): Boolean = title.isBlank()
