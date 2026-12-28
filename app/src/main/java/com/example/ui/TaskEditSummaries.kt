package com.example.ui

import java.text.SimpleDateFormat
import android.text.format.DateFormat
import com.example.text.AppText
import com.example.text.trn
import com.example.text.trKey
import com.example.text.tr
import com.example.data.local.entities.QuickLogMode
import com.example.launcher.QuickLogEditorText
import java.util.Calendar
import java.util.GregorianCalendar

/*
 * Option B task edit sheet: the value text on the right of each property row.
 * Pure functions, so the summaries are unit-tested without Compose. Display only: none of
 * them changes what the sheet saves.
 */

private val DAY_SHORT = listOf(
    trKey("day|Sun"), trKey("day|Mon"), trKey("day|Tue"), trKey("day|Wed"), trKey("day|Thu"), trKey("day|Fri"), trKey("day|Sat")
)
private val MONTH_SHORT = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** Repeat quick chips (index 0 = Sunday, as `TaskEntity.repeat`). */
internal val REPEAT_EVERY_DAY: List<Boolean> = List(7) { true }
internal val REPEAT_WEEKDAYS: List<Boolean> = List(7) { it in 1..5 }
internal val REPEAT_WEEKENDS: List<Boolean> = List(7) { it == 0 || it == 6 }

/** "Every day", "Weekdays", "Weekends", "Never", or the short day names ("Mon, Wed, Fri"). */
internal fun repeatSummary(days: List<Boolean>): String {
    val week = List(7) { days.getOrElse(it) { false } }
    return when {
        week.none { it } -> tr("Never")
        week == REPEAT_EVERY_DAY -> tr("Every day")
        week == REPEAT_WEEKDAYS -> tr("Weekdays")
        week == REPEAT_WEEKENDS -> tr("Weekends")
        else -> week.indices.filter { week[it] }.joinToString(", ") { tr(DAY_SHORT[it]) }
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
    if (AppText.lang != "en") {
        val pattern = DateFormat.getBestDateTimePattern(AppText.locale, "EEEdMMM")
        return SimpleDateFormat(pattern, AppText.locale).format(cal.time)
    }
    return "${tr(DAY_SHORT[dow])}, $d ${MONTH_SHORT[m - 1]}"
}

internal fun imagesSummary(n: Int): String = when (n) {
    0 -> tr("images|None")
    else -> trn("{n} image", "{n} images", n)
}

internal fun difficultySummary(difficulty: String): String = when (difficulty) {
    "trivial" -> tr("difficulty|Trivial")
    "easy" -> tr("difficulty|Easy")
    "medium" -> tr("difficulty|Medium")
    "hard" -> tr("difficulty|Hard")
    "log" -> tr("difficulty|Log")
    else -> difficulty.replaceFirstChar { it.uppercase() }
}

internal fun shortcutSummary(mode: QuickLogMode?): String {
    val m = mode ?: QuickLogMode.OFF
    return QuickLogEditorText.OPTIONS.firstOrNull { it.first == m }?.second?.let { tr(it) } ?: tr("Off")
}

/** The header title: "Edit habit" / "Edit daily" / "Edit to-do", or "New …" for a task not yet saved. */
internal fun editSheetTitle(type: String, isNew: Boolean): String {
    return when (type) {
        "habit" -> if (isNew) tr("New habit") else tr("Edit habit")
        "daily" -> if (isNew) tr("New daily") else tr("Edit daily")
        "todo" -> if (isNew) tr("New to-do") else tr("Edit to-do")
        else -> if (isNew) tr("New task") else tr("Edit task")
    }
}

/** Done / total checklist count for the checklist header ("2 / 5"). */
internal fun checklistCount(items: List<com.example.data.local.entities.ChecklistItem>): String =
    "${items.count { it.done }} / ${items.size}"

/**
 * Focus rule: the title is focused (keyboard opens, text selected) only when it is blank, i.e. a
 * new task or an empty title. A task that already has a title opens with the keyboard closed.
 */
internal fun shouldAutoFocusTitle(title: String): Boolean = title.isBlank()
