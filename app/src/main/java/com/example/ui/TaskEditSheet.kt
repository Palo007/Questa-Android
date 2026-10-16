package com.example.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Exposure
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entities.ChecklistItem
import com.example.data.local.entities.QuickLogMode
import com.example.data.local.entities.ReminderSpec
import com.example.data.local.entities.TagEntity
import com.example.data.local.entities.TaskEntity
import com.example.launcher.QuickLogShortcutEditor
import com.example.reminders.ReminderEditorRules
import com.example.reminders.SystemReminderClock
import com.example.ui.attachments.AttachmentStrip
import com.example.ui.attachments.LocalAttachmentRepository
import com.example.ui.gestures.PasteParse
import com.example.ui.gestures.reorderMove
import com.example.ui.theme.BorderLavender
import com.example.ui.theme.OptiRootTokens
import com.example.ui.theme.PrimaryNeon
import com.example.ui.theme.SecondaryPurple
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.flow.flowOf
import org.burnoutcrew.reorderable.ReorderableItem
import org.burnoutcrew.reorderable.detectReorder
import org.burnoutcrew.reorderable.rememberReorderableLazyListState
import org.burnoutcrew.reorderable.reorderable
import java.util.UUID

/**
 * Task editor, "Option B: property rows" layout. Header (Cancel, ⋮ Copy/Paste, Save), type pill,
 * title, notes, checklist, then one card of setting rows that open in place (one at a time),
 * History, and a bottom Delete + Save row. Behaviour is unchanged from the earlier stacked layout.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskEditSheet(
    task: TaskEntity?,
    availableTags: List<TagEntity> = emptyList(),
    /** (id, name, color): the id comes from [newTagId] so the task can hold it (CR-KT-008). */
    onCreateTag: (String, String, String) -> Unit = { _, _, _ -> },
    newTagId: () -> String = { com.example.ui.newTagId() },
    onDeleteTag: (String, String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    onDelete: () -> Unit = {},
    /** CR-KT-012: the "History" row (saved tasks only); null hides it. */
    onHistory: (() -> Unit)? = null,
    /** Last two args: habit up / down (null = untouched and on, Opti `t.up!==false`). */
    onSave: (String, String, String, String, List<Boolean>?, List<ChecklistItem>, List<String>, String, Int, Int, List<ReminderSpec>, QuickLogMode?, Boolean?, Boolean?) -> Unit
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // WP-8.16-R1: Opti openEdit focuses #eTitle and selects all of it (app.js:5876-5886).
    var titleField by remember {
        val t = task?.title ?: ""
        mutableStateOf(TextFieldValue(t, TextRange(0, t.length)))
    }
    val title = titleField.text
    val titleFocus = remember { FocusRequester() }
    val subtaskFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    FocusOnOpen(titleFocus)
    var notes by remember { mutableStateOf(task?.notes ?: "") }
    var type by remember { mutableStateOf(task?.type ?: "habit") }
    var difficulty by remember { mutableStateOf(task?.difficulty ?: "easy") }

    var resetFreq by remember { mutableStateOf(task?.resetFreq ?: "daily") }
    var editedCUp by remember { mutableIntStateOf(task?.cUp ?: 0) }
    var editedCDown by remember { mutableIntStateOf(task?.cDown ?: 0) }
    // WP-8.13 patch D-1: the per-habit Android shortcut (Opti app.js:6006-6011).
    var quickLog by remember { mutableStateOf(task?.quickLog) }
    // Opti app.js:6280-6281: habit "+ Positive" / "− Negative". Kept as-is (null stays null)
    // until toggled; a toggle writes `!(x!==false)`. Both may be off (no guard in Opti).
    var habitUp by remember { mutableStateOf(task?.up) }
    var habitDown by remember { mutableStateOf(task?.down) }

    // Tags selection state
    var selectedTags by remember { mutableStateOf(task?.tags ?: emptyList()) }

    // Dailies repetition array (Sun..Sat)
    var repeatDays by remember {
        mutableStateOf(
            task?.repeat ?: listOf(true, true, true, true, true, true, true)
        )
    }

    // WP-8.11: reminder draft (app.js:5863-5873), saved via ReminderEditorRules.save
    var reminderDraft by remember { mutableStateOf(ReminderEditorRules.draftFrom(task?.reminders, SystemReminderClock.nowMs())) }

    // Checklist state
    var checklistItems by remember { mutableStateOf(task?.checklist ?: emptyList()) }
    var newChecklistItemText by remember { mutableStateOf("") }

    val initialDraft = remember {
        EditSheetDraft(
            title = titleField.text,
            notes = notes,
            type = type,
            difficulty = difficulty,
            resetFreq = resetFreq,
            cUp = editedCUp,
            cDown = editedCDown,
            quickLog = quickLog,
            tags = selectedTags,
            repeatDays = repeatDays,
            checklist = checklistItems,
            reminders = reminderDraft,
            up = habitUp,
            down = habitDown,
        )
    }
    val isDirtyNow: () -> Boolean = {
        isEditSheetDirty(
            initialDraft,
            EditSheetDraft(
                title = titleField.text,
                notes = notes,
                type = type,
                difficulty = difficulty,
                resetFreq = resetFreq,
                cUp = editedCUp,
                cDown = editedCDown,
                quickLog = quickLog,
                tags = selectedTags,
                repeatDays = repeatDays,
                checklist = checklistItems,
                reminders = reminderDraft,
                up = habitUp,
                down = habitDown,
            )
        )
    }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    // CR-KT-012: the discard guard was opened by "History", so Discard goes there instead of closing.
    var historyAfterDiscard by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value -> value != SheetValue.Hidden || !isDirtyNow() },
    )

    BackHandler(enabled = isDirtyNow() && !showDiscardConfirm) { showDiscardConfirm = true }

    // One save path for both Save buttons and Enter (Opti onSheetKeydown -> saveTask, app.js:5961-5973).
    // The keyboard is closed first, as Opti's closeSheet removes the focused input.
    // WP-8.22-A: a blank title saves as "Untitled" and blank subtasks are dropped (app.js:6049, 6057).
    val saveNow: () -> Unit = {
        keyboard?.hide()
        onSave(
            type,
            EditorTitleRules.task(title),
            notes,
            difficulty,
            EditorTitleRules.repeat(type, task, repeatDays), // CR-KT-017: never drops a stored repeat
            EditorTitleRules.checklist(checklistItems),
            tagTokensToIds(selectedTags, availableTags), // CR-KT-008: names -> ids on save
            resetFreq,
            editedCUp,
            editedCDown,
            ReminderEditorRules.save(task?.reminders, reminderDraft, type, if (type == "daily") repeatDays else null, SystemReminderClock.nowMs()),
            quickLog,
            habitUp,
            habitDown
        )
    }
    val cancelNow: () -> Unit = { if (isDirtyNow()) showDiscardConfirm = true else onDismiss() }
    val addPendingSubtask: () -> Unit = {
        if (newChecklistItemText.isNotEmpty()) {
            checklistItems = checklistItems + ChecklistItem(
                id = UUID.randomUUID().toString(),
                text = newChecklistItemText,
                done = false
            )
            newChecklistItemText = ""
        }
    }
    val isSaved = task != null && task.id.isNotEmpty()

    // Accordion: the key of the one open property row, or null.
    var openRow by remember { mutableStateOf<String?>(null) }
    val toggleRow: (String) -> Unit = { key -> openRow = if (openRow == key) null else key }

    // CR-KT-015: the Images row exists only when the data layer provides a repository.
    val attachRepo = LocalAttachmentRepository.current
    val attachId = task?.id?.takeIf { it.isNotEmpty() }
    val imageCount by remember(attachRepo, attachId) {
        attachId?.let { attachRepo?.attachments(it) } ?: flowOf(emptyList())
    }.collectAsState(emptyList())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Header: Cancel | ⋮ (Copy, Paste) | Save
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = cancelNow,
                    modifier = Modifier.heightIn(min = 44.dp).testTag("cancel_task_button")
                ) { Text("Cancel", color = TextSecondary) }
                Spacer(Modifier.weight(1f))
                // PX-95: Opti's 📋 paste and ⧉ copy buttons (app.js:5983-5984, :6233-6394), now in a menu.
                val clipboard = LocalClipboardManager.current
                val sheetContext = LocalContext.current
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(44.dp).testTag("task_more_button")
                    ) { Icon(Icons.Default.MoreVert, contentDescription = "More", tint = TextSecondary) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Copy") },
                            onClick = {
                                menuOpen = false
                                clipboard.setText(AnnotatedString(PasteParse.copyText(title, notes, checklistItems)))
                                Toast.makeText(sheetContext, PasteParse.COPIED_TOAST, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.testTag("copy_task_button")
                        )
                        DropdownMenuItem(
                            text = { Text("Paste") },
                            onClick = {
                                menuOpen = false
                                val r = PasteParse.fromClipboard(clipboard.getText()?.text)
                                if (r == null) {
                                    Toast.makeText(sheetContext, PasteParse.EMPTY_CLIPBOARD_TOAST, Toast.LENGTH_SHORT).show()
                                } else {
                                    r.title?.let { titleField = TextFieldValue(it, TextRange(it.length)) }
                                    r.checklist?.let { checklistItems = it }
                                    r.notes?.let { notes = it }
                                    Toast.makeText(sheetContext, r.toast, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.testTag("paste_task_button")
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = saveNow,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("save_task_button")
                ) { Text("Save") }
            }

            // 2. Type pill, title, notes
            Text(
                typePillText(type, isNew = !isSaved),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = PrimaryNeon,
                modifier = Modifier
                    .background(SecondaryPurple.copy(alpha = 0.25f), RoundedCornerShape(50))
                    .border(1.dp, SecondaryPurple, RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 3.dp)
                    .testTag("task_type_pill")
            )

            // Opti #eTitle is a one-line <input>; Enter saves & closes (onSheetKeydown).
            BasicTextField(
                value = titleField,
                onValueChange = { titleField = it },
                singleLine = true,
                textStyle = TextStyle(fontSize = 23.sp, fontWeight = FontWeight.Bold, color = TextPrimary),
                cursorBrush = SolidColor(PrimaryNeon),
                keyboardOptions = OptiKeyboard.TextDone,
                keyboardActions = KeyboardActions(onDone = { saveNow() }),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
                        if (titleField.text.isEmpty()) {
                            Text("Title", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = TextSecondary.copy(alpha = 0.6f))
                        }
                        inner()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(titleFocus)
                    .testTag("task_title_input")
            )

            // Opti #eNotes is a <textarea>, so Enter types a newline.
            BasicTextField(
                value = notes,
                onValueChange = { notes = it },
                textStyle = TextStyle(fontSize = 15.sp, color = TextSecondary),
                cursorBrush = SolidColor(PrimaryNeon),
                keyboardOptions = OptiKeyboard.Text,
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.TopStart) {
                        if (notes.isEmpty()) {
                            Text("Notes", fontSize = 15.sp, color = TextSecondary.copy(alpha = 0.6f))
                        }
                        inner()
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("task_notes_input")
            )

            // 3. Checklist (dailies & todos)
            if (type == "daily" || type == "todo") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Drag-to-reorder (P12/2b): small drag handle, immediate pickup (detectReorder),
                    // scoped to this task's in-memory checklist working copy only.
                    val checklistListState = rememberLazyListState()
                    val checklistReorderState = rememberReorderableLazyListState(
                        listState = checklistListState,
                        onMove = { from, to -> reorderMove(checklistItems, from, to, checklistListState)?.let { checklistItems = it } }
                    )

                    LazyColumn(
                        state = checklistReorderState.listState,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .reorderable(checklistReorderState)
                    ) {
                        itemsIndexed(checklistItems, key = { _, item -> item.id }) { index, item ->
                            ReorderableItem(checklistReorderState, key = item.id, defaultDraggingModifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) { isDragging ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .shadow(if (isDragging) 4.dp else 0.dp, RoundedCornerShape(6.dp)),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.DragIndicator,
                                        contentDescription = "Drag to reorder",
                                        tint = TextSecondary,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .detectReorder(checklistReorderState)
                                            .testTag("drag_handle_subtask_$index")
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(if (item.done) OptiRootTokens.Green else Color(0xFF2A1947), RoundedCornerShape(5.dp))
                                            .border(1.dp, if (item.done) OptiRootTokens.Green else BorderLavender, RoundedCornerShape(5.dp))
                                            .clickable {
                                                checklistItems = checklistItems.map { if (it.id == item.id) it.copy(done = !it.done) else it }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (item.done) {
                                            Text("✔", fontSize = 13.sp, color = Color.White)
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    // Opti drawChecklist (app.js:6035): each row is a text <input> bound to
                                    // EDIT.checklist[i].text, so a saved subtask stays editable. Enter saves
                                    // the task (onSheetKeydown); blank rows are dropped at save.
                                    BasicTextField(
                                        value = item.text,
                                        onValueChange = { v -> checklistItems = checklistItems.map { if (it.id == item.id) it.copy(text = v) else it } },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            fontSize = 14.sp,
                                            color = if (item.done) TextSecondary else TextPrimary,
                                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                                        ),
                                        cursorBrush = SolidColor(PrimaryNeon),
                                        keyboardOptions = OptiKeyboard.TextDone,
                                        keyboardActions = KeyboardActions(onDone = { saveNow() }),
                                        modifier = Modifier
                                            .weight(1f)
                                            // Opti's row is a boxed <input>; a thin underline shows it is editable.
                                            .drawBehind {
                                                drawLine(BorderLavender.copy(alpha = 0.5f), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                                            }
                                            .padding(vertical = 6.dp)
                                            .testTag("subtask_text_${item.id}")
                                    )

                                    IconButton(
                                        onClick = { checklistItems = checklistItems.filter { it.id != item.id } },
                                        modifier = Modifier.size(44.dp).testTag("delete_subtask_$index")
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove sub-task", tint = OptiRootTokens.Hp, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newChecklistItemText,
                            onValueChange = { newChecklistItemText = it },
                            placeholder = { Text("Add checklist item", fontSize = 13.sp) },
                            // Opti subtask rows are <input>s inside #sheet, so Enter there saves the
                            // task with the typed row (onSheetKeydown). Here the typed row is the
                            // pending text: add it, then save.
                            singleLine = true,
                            keyboardOptions = OptiKeyboard.TextDone,
                            keyboardActions = KeyboardActions(onDone = { addPendingSubtask(); saveNow() }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PrimaryNeon,
                                unfocusedBorderColor = BorderLavender,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(subtaskFocus)
                                .testTag("checklist_subtask_input")
                        )
                        IconButton(
                            onClick = {
                                addPendingSubtask()
                                // Opti addSubtask (app.js:5937-5949) focuses the row just added so
                                // typing goes on at once; here that row is this input.
                                runCatching { subtaskFocus.requestFocus() }
                            },
                            modifier = Modifier.size(48.dp).testTag("add_subtask_button")
                        ) {
                            Icon(Icons.Default.AddCircle, contentDescription = "Add sub-task", tint = OptiRootTokens.Green)
                        }
                    }
                }
            }

            // 4. Properties card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceDark)
                    .border(1.dp, BorderLavender, RoundedCornerShape(16.dp))
                    .animateContentSize()
            ) {
                // Difficulty is always the first row; every other row gets a divider above it.
                // (A mutable "first" flag breaks when only one row recomposes.)
                val row: @Composable (String, ImageVector, String, String, Boolean, @Composable ColumnScope.() -> Unit) -> Unit =
                    { key, icon, label, summary, on, content ->
                        if (key != "difficulty") HorizontalDivider(color = BorderLavender.copy(alpha = 0.4f), thickness = 1.dp)
                        PropertyRow(key, icon, label, summary, on, openRow == key, { toggleRow(key) }, content)
                    }

                row("difficulty", Icons.Default.Speed, "Difficulty", difficultySummary(difficulty), true) {
                    Text("Multiplies rewards & miss damage", fontSize = 12.sp, color = TextSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        difficultyOptions(type).forEach { (diff, label) ->
                            SegmentButton(label, difficulty == diff, Modifier.weight(1f).testTag("diff_tab_$diff")) { difficulty = diff }
                        }
                    }
                }

                if (type == "habit") {
                    val upOn = habitUp != false
                    val downOn = habitDown != false
                    row("buttons", Icons.Default.Exposure, "Buttons", buttonsSummary(habitUp, habitDown, editedCUp, editedCDown), upOn || downOn) {
                        // Opti app.js:6279-6282: the + / − toggles; counters compound reward / damage.
                        Text("+ rewards XP/gold; − costs HP. Enable either or both.", fontSize = 12.sp, color = TextSecondary)
                        listOf(true, false).forEach { isUp ->
                            val isOn = if (isUp) upOn else downOn
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SegmentButton(
                                    if (isUp) "+ Positive" else "− Negative",
                                    isOn,
                                    Modifier.weight(1f).testTag(if (isUp) "habit_up_toggle" else "habit_down_toggle")
                                ) {
                                    if (isUp) habitUp = !(habitUp != false) else habitDown = !(habitDown != false)
                                }
                                val count = if (isUp) editedCUp else editedCDown
                                val name = if (isUp) "Up" else "Down"
                                IconButton(
                                    onClick = { if (isUp) { if (editedCUp > 0) editedCUp-- } else { if (editedCDown > 0) editedCDown-- } },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Default.Remove, contentDescription = "Decrease $name", tint = TextSecondary, modifier = Modifier.size(18.dp))
                                }
                                Text("$count", color = TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                IconButton(
                                    onClick = { if (isUp) editedCUp++ else editedCDown++ },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Increase $name", tint = if (isUp) OptiRootTokens.Green else OptiRootTokens.Hp, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    row("reset", Icons.Default.Refresh, "Counters reset", resetSummary(resetFreq), true) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf("daily" to "Daily", "weekly" to "Weekly", "monthly" to "Monthly").forEach { (freq, label) ->
                                SegmentButton(label, resetFreq == freq, Modifier.weight(1f)) { resetFreq = freq }
                            }
                        }
                    }
                }

                if (type == "daily") {
                    row("repeats", Icons.Default.Repeat, "Repeats", repeatSummary(repeatDays), repeatDays.any { it }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            listOf("S", "M", "T", "W", "T", "F", "S").forEachIndexed { index, day ->
                                val isSelected = repeatDays[index]
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) PrimaryNeon else BorderLavender.copy(alpha = 0.2f))
                                        .border(1.dp, if (isSelected) PrimaryNeon else BorderLavender, CircleShape)
                                        .clickable {
                                            val newDays = repeatDays.toMutableList()
                                            newDays[index] = !isSelected
                                            repeatDays = newDays
                                        }
                                        .testTag("repeat_day_$index"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        day,
                                        color = if (isSelected) Color.White else TextSecondary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("Every day" to REPEAT_EVERY_DAY, "Weekdays" to REPEAT_WEEKDAYS, "Weekends" to REPEAT_WEEKENDS).forEach { (label, preset) ->
                                SegmentButton(label, repeatDays == preset, Modifier.weight(1f)) { repeatDays = preset }
                            }
                        }
                    }
                }

                row("reminder", Icons.Default.Notifications, "Reminder", reminderSummary(type, reminderDraft), reminderDraft.enabled) {
                    // WP-8.11: reminder editor (app.js:6039 drawReminderEditor)
                    ReminderEditor(type = type, repeat = repeatDays, value = reminderDraft, onChange = { reminderDraft = it })
                }

                row("tags", Icons.Default.LocalOffer, "Tags", tagsSummary(selectedTags, availableTags), tagsSummary(selectedTags, availableTags) != "None") {
                    TagsEditor(
                        availableTags = availableTags,
                        selectedTags = selectedTags,
                        onSelectedChange = { selectedTags = it },
                        onCreateTag = onCreateTag,
                        newTagId = newTagId,
                        onDeleteTag = onDeleteTag,
                    )
                }

                if (attachRepo != null) {
                    row("images", Icons.Default.Image, "Images", imagesSummary(imageCount.size), imageCount.isNotEmpty()) {
                        // CR-KT-015: the "Images" strip.
                        AttachmentStrip(taskId = task?.id)
                    }
                }

                if (type == "habit") {
                    row("shortcut", Icons.Default.TouchApp, "Android shortcut", shortcutSummary(quickLog), (quickLog ?: QuickLogMode.OFF) != QuickLogMode.OFF) {
                        QuickLogShortcutEditor(quickLog, { quickLog = it }, Modifier.testTag("quicklog_editor"))
                    }
                }
            }

            // 5. CR-KT-012: "History" opens the Activity tab filtered by this task.
            if (onHistory != null && isSaved) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            if (isDirtyNow()) { historyAfterDiscard = true; showDiscardConfirm = true } else onHistory()
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp)
                        .testTag("edit_history_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.History, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("History", color = TextPrimary, modifier = Modifier.weight(1f))
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = TextSecondary)
                }
            }

            // 6. Bottom actions: Delete (saved tasks) + a wide Save.
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSaved) {
                    OutlinedIconButton(
                        onClick = { showDeleteConfirm = true },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, OptiRootTokens.Hp),
                        modifier = Modifier.width(56.dp).height(52.dp).testTag("delete_task_button")
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = OptiRootTokens.Hp)
                    }
                }
                Button(
                    onClick = saveNow,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(52.dp).testTag("save_task_button_bottom")
                ) {
                    Text("Save", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Delete confirmation dialog
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("Delete this task?") },
                    text = { Text("This cannot be undone.") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showDeleteConfirm = false
                                onDelete()
                            },
                            modifier = Modifier.testTag("confirm_delete_task_button")
                        ) {
                            Text("Delete", color = OptiRootTokens.Hp)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDeleteConfirm = false }) {
                            Text("Cancel")
                        }
                    },
                    containerColor = SurfaceDark
                )
            }

            // Unsaved-changes guard: reached from Cancel and system Back when the draft is dirty
            // (sheet drag/scrim are blocked silently by the sheetState gate above).
            if (showDiscardConfirm) {
                AlertDialog(
                    onDismissRequest = { showDiscardConfirm = false; historyAfterDiscard = false },
                    title = { Text("Discard changes?") },
                    text = { Text("You have unsaved changes in this task.") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showDiscardConfirm = false
                                saveNow()
                                // Review MINOR-2: Save from the History guard still goes to Activity.
                                if (historyAfterDiscard) onHistory?.invoke()
                                historyAfterDiscard = false
                            },
                            modifier = Modifier.testTag("discard_dialog_save_button")
                        ) {
                            Text("Save", color = PrimaryNeon)
                        }
                    },
                    dismissButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { showDiscardConfirm = false; historyAfterDiscard = false },
                                modifier = Modifier.testTag("discard_dialog_keep_editing_button")
                            ) {
                                Text("Keep Editing")
                            }
                            TextButton(
                                onClick = {
                                    showDiscardConfirm = false
                                    if (historyAfterDiscard) onHistory?.invoke() else onDismiss()
                                    historyAfterDiscard = false
                                },
                                modifier = Modifier.testTag("discard_dialog_discard_button")
                            ) {
                                Text("Discard", color = OptiRootTokens.Hp)
                            }
                        }
                    },
                    containerColor = SurfaceDark
                )
            }
        }
    }
}

/** One property row: icon, label, value summary, chevron; tapping opens [content] below it. */
@Composable
private fun PropertyRow(
    key: String,
    icon: ImageVector,
    label: String,
    summary: String,
    on: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = 52.dp)
                .padding(horizontal = 14.dp)
                .testTag("edit_row_$key"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = if (open) PrimaryNeon else TextSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, color = TextPrimary, fontSize = 15.sp)
            Spacer(Modifier.width(12.dp))
            Text(
                summary,
                color = if (on) PrimaryNeon else TextSecondary,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.weight(1f).testTag("edit_row_${key}_value")
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                if (open) Icons.Default.KeyboardArrowUp else Icons.Default.ChevronRight,
                contentDescription = null,
                tint = TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        if (open) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content
            )
        }
    }
}

/** A selectable segment (difficulty, counters reset, habit buttons, repeat presets). */
@Composable
private fun SegmentButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) SecondaryPurple else SurfaceDark,
            contentColor = if (selected) Color.White else TextSecondary
        ),
        border = BorderStroke(1.dp, if (selected) SecondaryPurple else BorderLavender),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.heightIn(min = 44.dp)
    ) {
        Text(label, fontSize = 12.sp, maxLines = 1)
    }
}

/** The Tags row body: tag chips (wrapping) and the "+ New tag" inline panel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsEditor(
    availableTags: List<TagEntity>,
    selectedTags: List<String>,
    onSelectedChange: (List<String>) -> Unit,
    onCreateTag: (String, String, String) -> Unit,
    newTagId: () -> String,
    onDeleteTag: (String, String) -> Unit,
) {
    var showNewTagInput by remember { mutableStateOf(false) }
    var newTagName by remember { mutableStateOf("") }
    val tagColors = listOf("#90E0EF", "#FFD166", "#FF9F1C", "#EF476F", "#06D6A0", "#118AB2", "#8338EC")
    var newTagColor by remember { mutableStateOf(tagColors[0]) }
    // Opti addTagToEdit (app.js:3299-3301): addTag trims, refuses empty, reuses a tag whose
    // name matches ignoring case (3259), attaches the tag to the task, and always clears the input.
    val addTagNow: () -> Unit = {
        EditorTitleRules.tagName(newTagName)?.let { name ->
            val ex = EditorTitleRules.existingTag(name, availableTags)
            // CR-KT-008: attach the tag ID; a new tag's id is chosen here, before the save.
            val createdId = if (ex == null) newTagId().also { onCreateTag(it, name, newTagColor) } else ""
            onSelectedChange(attachEditorTag(selectedTags, ex, createdId))
            showNewTagInput = false
        }
        newTagName = ""
    }

    if (availableTags.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            availableTags.forEach { tag ->
                val isSelected = holdsTag(selectedTags, tag)
                val tagColor = safeTagColor(tag.color)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) tagColor.copy(alpha = 0.3f) else SurfaceDark)
                        .border(1.dp, if (isSelected) tagColor else BorderLavender, RoundedCornerShape(16.dp))
                        .clickable { onSelectedChange(toggleEditorTag(selectedTags, tag)) }
                        .heightIn(min = 44.dp)
                        .padding(start = 12.dp)
                        .testTag("task_tag_${tag.name}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tag.name,
                        fontSize = 13.sp,
                        color = if (isSelected) TextPrimary else TextSecondary
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clickable {
                                onDeleteTag(tag.id, tag.name)
                                onSelectedChange(removeEditorTag(selectedTags, tag))
                            }
                            .testTag("delete_tag_${tag.name}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Delete tag", tint = OptiRootTokens.Hp, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    } else {
        Text("No custom tags created yet.", fontSize = 12.sp, color = TextSecondary)
    }

    Text(
        text = if (showNewTagInput) "Close" else "+ New tag",
        color = PrimaryNeon,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable { showNewTagInput = !showNewTagInput }
            .heightIn(min = 44.dp)
            .padding(horizontal = 4.dp, vertical = 12.dp)
            .testTag("toggle_new_tag_input_button")
    )

    if (showNewTagInput) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderLavender, RoundedCornerShape(8.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newTagName,
                onValueChange = { newTagName = it },
                label = { Text("New Tag Name", fontSize = 12.sp) },
                // Opti #eTagInput: Enter adds the tag and does not save the task (app.js:3313).
                singleLine = true,
                keyboardOptions = OptiKeyboard.TextDone,
                keyboardActions = KeyboardActions(onDone = { addTagNow() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PrimaryNeon,
                    unfocusedBorderColor = BorderLavender,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.fillMaxWidth().testTag("new_tag_name_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    tagColors.forEach { colorHex ->
                        val isSelected = newTagColor == colorHex
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable { newTagColor = colorHex },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color(android.graphics.Color.parseColor(colorHex)))
                                    .border(if (isSelected) 2.dp else 1.dp, if (isSelected) Color.White else Color.Transparent, CircleShape)
                            )
                        }
                    }
                }

                Button(
                    onClick = { addTagNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("create_tag_button")
                ) {
                    Text("Add", fontSize = 12.sp, color = Color.Black)
                }
            }
        }
    }
}
