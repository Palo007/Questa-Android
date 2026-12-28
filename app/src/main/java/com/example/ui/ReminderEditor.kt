package com.example.ui

import com.example.text.tr
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.reminders.LocalNow
import com.example.reminders.ReminderEditorRules
import com.example.reminders.SystemReminderClock
import java.util.TimeZone
import com.example.ui.theme.EditSheetColors as C

/**
 * WP-8.11: the task-sheet reminder section, Opti `drawReminderEditor` (app.js:5888-5930), laid
 * out as the Option C mockup. Same state and rules as before: an on/off switch; when on, a time
 * (TimePickerDialog), plus a date for a to-do, the reminder days for a habit, or a hint that a
 * daily follows its repeat days. State is the sheet's [ReminderEditorRules.Draft];
 * [ReminderEditorRules.save] runs on Save.
 */
@Composable
fun ReminderSection(
    type: String,
    repeat: List<Boolean>?,
    value: ReminderEditorRules.Draft,
    onChange: (ReminderEditorRules.Draft) -> Unit
) {
    val context = LocalContext.current
    val time = value.time.ifEmpty { "09:00" }
    val pickTime: () -> Unit = {
        val (h, m) = parseHm(value.time)
        TimePickerDialog(context, { _, hh, mm ->
            onChange(value.copy(time = "${pad2(hh)}:${pad2(mm)}"))
        }, h, m, true).show()
    }
    val toggle: (Boolean) -> Unit = { onChange(value.copy(enabled = it)) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (type) {
            "todo" -> {
                SectionCaption(tr("Reminder"))
                ReminderRow(Icons.Outlined.Notifications, tr("Remind me")) {
                    EditSwitch(value.enabled, toggle, Modifier.testTag("reminderEnabled"))
                }
                if (value.enabled) {
                    ReminderRow(Icons.Outlined.CalendarToday, tr("date|On")) {
                        ValuePill(reminderDateLabel(value.date) ?: value.date, Modifier.testTag("reminderDate")) {
                            val p = value.date.split("-").mapNotNull { it.toIntOrNull() }
                            // A stored date that is no date opens on today, so it can be replaced.
                            val now = LocalNow.of(SystemReminderClock.nowMs(), TimeZone.getDefault())
                            val (y0, m0, d0) = if (p.size == 3) p else now.dateDash.split("-").map { it.toInt() }
                            DatePickerDialog(context, { _, y, mo, d ->
                                onChange(value.copy(date = "$y-${pad2(mo + 1)}-${pad2(d)}"))
                            }, y0, m0 - 1, d0).show()
                        }
                        Spacer(Modifier.width(8.dp))
                        ValuePill(time, Modifier.testTag("reminderTime"), pickTime)
                    }
                }
            }
            "daily" -> {
                ReminderRow(Icons.Outlined.Notifications, tr("Remind me")) {
                    if (value.enabled) {
                        ValuePill(time, Modifier.testTag("reminderTime"), pickTime)
                        Spacer(Modifier.width(8.dp))
                    }
                    EditSwitch(value.enabled, toggle, Modifier.testTag("reminderEnabled"))
                }
                if (value.enabled) {
                    // app.js:5922-5925: `(t.repeat||[])`, "Never" when no day is on.
                    Text(
                        tr("Follows this daily's repeat days: {days}", "days" to repeatSummary(repeat ?: emptyList())),
                        fontSize = 12.sp,
                        color = C.Muted
                    )
                }
            }
            else -> {
                ReminderRow(Icons.Outlined.Notifications, tr("Reminder")) {
                    Text(
                        if (value.enabled) time else tr("Off"),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (value.enabled) C.Accent else C.Muted
                    )
                    Spacer(Modifier.width(8.dp))
                    EditSwitch(value.enabled, toggle, Modifier.testTag("reminderEnabled"))
                }
                if (value.enabled) {
                    ValuePill(time, Modifier.testTag("reminderTime"), pickTime)
                    DayChips(value.days, { i ->
                        val d = value.days.toMutableList()
                        while (d.size < 7) d.add(false)
                        d[i] = !d[i]
                        onChange(value.copy(days = d))
                    }, tagPrefix = "reminderDay")
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(icon: ImageVector, label: String, trailing: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = C.Muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = C.Ink, modifier = Modifier.weight(1f))
        trailing()
    }
}

private fun pad2(n: Int): String = if (n < 10) "0$n" else n.toString()

private fun parseHm(s: String): Pair<Int, Int> {
    val p = s.split(":")
    val h = p.getOrNull(0)?.toIntOrNull()?.takeIf { it in 0..23 } ?: 9
    val m = p.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
    return h to m
}
