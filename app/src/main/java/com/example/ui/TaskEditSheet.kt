package com.example.ui

import com.example.text.tr
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Exposure
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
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
import com.example.reminders.PrefNotificationGate
import com.example.reminders.ReminderEditorRules
import com.example.reminders.SystemReminderClock
import com.example.ui.attachments.AttachmentStrip
import com.example.ui.attachments.LocalAttachmentRepository
import com.example.ui.gestures.PasteParse
import com.example.ui.gestures.reorderMove
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.burnoutcrew.reorderable.ReorderableItem
import org.burnoutcrew.reorderable.detectReorder
import org.burnoutcrew.reorderable.rememberReorderableLazyListState
import org.burnoutcrew.reorderable.reorderable
import java.util.UUID
import com.example.ui.theme.EditSheetColors as C

/**
 * Task editor, "Option C" layout: header (Cancel | type icon + "Edit habit" | ⋯ Copy/Paste | Save),
 * dark boxes for title, notes and checklist, then ONE purple settings block (habit buttons and
 * counters, daily repeat days, tags, reminder, then accordion rows for Difficulty, Images and the
 * Android shortcut), History, and a bottom Delete + Save bar. Behaviour is unchanged from Option B,
 * except that the title is auto-focused only when it is blank ([shouldAutoFocusTitle]).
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
    // Option C: only a blank title is focused; a titled task opens with the keyboard closed.
    val autoFocusTitle = remember { shouldAutoFocusTitle(task?.title ?: "") }
    var titleField by remember {
        val t = task?.title ?: ""
        mutableStateOf(TextFieldValue(t, if (autoFocusTitle) TextRange(0, t.length) else TextRange(t.length)))
    }
    val title = titleField.text
    val titleFocus = remember { FocusRequester() }
    val subtaskFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (autoFocusTitle) FocusOnOpen(titleFocus)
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
    var checklistItems by remember { mutableStateOf(EditorTitleRules.withUniqueIds(task?.checklist ?: emptyList())) }
    var newChecklistItemText by remember { mutableStateOf("") }
    var subtasksAdded by remember { mutableIntStateOf(0) } // each one scrolls the list to the new row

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
        // A subtask typed but not added yet is a change too: Save keeps it.
        newChecklistItemText.isNotBlank() || isEditSheetDirty(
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

    val addPendingSubtask: () -> Unit = {
        if (newChecklistItemText.isNotEmpty()) {
            checklistItems = checklistItems + ChecklistItem(
                id = UUID.randomUUID().toString(),
                text = newChecklistItemText,
                done = false
            )
            newChecklistItemText = ""
            subtasksAdded++
        }
    }

    // One save path for both Save buttons and Enter (Opti onSheetKeydown -> saveTask, app.js:5961-5973).
    // The keyboard is closed first, as Opti's closeSheet removes the focused input.
    // WP-8.22-A: a blank title saves as "Untitled" and blank subtasks are dropped (app.js:6049, 6057).
    // A subtask still in the "Add item" field is saved with the task, as Opti's typed row is.
    val appContext = LocalContext.current.applicationContext
    val saveNow: () -> Unit = {
        addPendingSubtask()
        keyboard?.hide()
        val nowMs = SystemReminderClock.nowMs()
        val reminders = ReminderEditorRules.save(task?.reminders, reminderDraft, type, if (type == "daily") repeatDays else null, nowMs)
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
            reminders,
            quickLog,
            habitUp,
            habitDown
        )
        if (ReminderEditorRules.savedTooLate(task?.reminders?.firstOrNull(), reminders.firstOrNull(), task?.done == true, nowMs)) {
            Toast.makeText(appContext, tr(ReminderEditorRules.PASSED_NOTICE), Toast.LENGTH_LONG).show()
        } else if (!(type == "todo" && task?.done == true) &&
            ReminderEditorRules.setOrMoved(task?.reminders?.firstOrNull(), reminders.firstOrNull())
        ) {
            // The sheet closes now, so its own scope would end before the answer.
            MainScope().launch {
                if (!PrefNotificationGate.forApp(appContext).canNotify()) {
                    Toast.makeText(appContext, tr(ReminderEditorRules.NOTIFICATIONS_OFF_NOTICE), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    val cancelNow: () -> Unit = { if (isDirtyNow()) showDiscardConfirm = true else onDismiss() }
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
        // system Back inside the sheet's own window lands here: ask before losing changes
        onDismissRequest = cancelNow,
        sheetState = sheetState,
        containerColor = C.SheetBg,
        contentColor = C.Ink,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(C.Line)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 1. Header: Cancel | type icon + title | ⋯ (Copy, Paste) | Save
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = cancelNow,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("cancel_task_button")
                ) { Text(tr("Cancel"), color = C.Muted, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.weight(1f))
                Icon(
                    typeIcon(type),
                    contentDescription = null,
                    tint = C.Accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    editSheetTitle(type, isNew = !isSaved),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = C.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("task_type_pill")
                )
                Spacer(Modifier.weight(1f))
                // PX-95: Opti's 📋 paste and ⧉ copy buttons (app.js:5983-5984, :6233-6394), now in a menu.
                val clipboard = LocalClipboardManager.current
                val sheetContext = LocalContext.current
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(44.dp).testTag("task_more_button")
                    ) { Icon(Icons.Default.MoreHoriz, contentDescription = tr("More"), tint = C.Accent) }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        containerColor = C.Block,
                        border = BorderStroke(1.dp, C.Line),
                    ) {
                        val itemColors = MenuDefaults.itemColors(textColor = C.Ink)
                        DropdownMenuItem(
                            text = { Text(tr("Copy")) },
                            colors = itemColors,
                            onClick = {
                                menuOpen = false
                                clipboard.setText(AnnotatedString(PasteParse.copyText(title, notes, checklistItems)))
                                Toast.makeText(sheetContext, tr("Copied"), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.testTag("copy_task_button")
                        )
                        DropdownMenuItem(
                            text = { Text(tr("Paste")) },
                            colors = itemColors,
                            onClick = {
                                menuOpen = false
                                val r = PasteParse.fromClipboard(clipboard.getText()?.text)
                                if (r == null) {
                                    Toast.makeText(sheetContext, tr("Clipboard is empty"), Toast.LENGTH_SHORT).show()
                                } else {
                                    r.title?.let { titleField = TextFieldValue(it, TextRange(it.length)) }
                                    r.checklist?.let { checklistItems = it }
                                    r.notes?.let { notes = it }
                                    val pasted = if (r.toast == "Title pasted") tr("Title pasted") else tr("Task pasted")
                                    Toast.makeText(sheetContext, pasted, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.testTag("paste_task_button")
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = saveNow,
                    colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = C.OnAccent),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.height(40.dp).testTag("save_task_button")
                ) { Text(tr("Save"), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
            }

            // 2. Title (Opti #eTitle is a one-line <input>; Enter saves & closes, onSheetKeydown).
            DarkBox {
                BasicTextField(
                    value = titleField,
                    onValueChange = { titleField = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = C.Ink),
                    cursorBrush = SolidColor(C.Accent),
                    keyboardOptions = OptiKeyboard.TextDone,
                    keyboardActions = KeyboardActions(onDone = { saveNow() }),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 32.dp), contentAlignment = Alignment.CenterStart) {
                            if (titleField.text.isEmpty()) {
                                Text(tr("Title"), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = C.Muted.copy(alpha = 0.6f))
                            }
                            inner()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(titleFocus)
                        .testTag("task_title_input")
                )
            }

            // 3. Notes (Opti #eNotes is a <textarea>, so Enter types a newline).
            DarkBox {
                BasicTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    textStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, color = C.Muted),
                    cursorBrush = SolidColor(C.Accent),
                    keyboardOptions = OptiKeyboard.Text,
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 24.dp), contentAlignment = Alignment.TopStart) {
                            if (notes.isEmpty()) {
                                Text(tr("Notes"), fontSize = 14.sp, lineHeight = 20.sp, color = C.Muted.copy(alpha = 0.6f))
                            }
                            inner()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("task_notes_input")
                )
            }

            // 4. Checklist (dailies & todos)
            if (type == "daily" || type == "todo") {
                DarkBox {
                    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionCaption(tr("Checklist"), Modifier.weight(1f))
                        Text(checklistCount(checklistItems), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = C.Green)
                    }
                    // Drag-to-reorder (P12/2b): small drag handle, immediate pickup (detectReorder),
                    // scoped to this task's in-memory checklist working copy only.
                    val checklistListState = rememberLazyListState()
                    LaunchedEffect(subtasksAdded) {
                        if (subtasksAdded > 0 && checklistItems.isNotEmpty()) checklistListState.animateScrollToItem(checklistItems.lastIndex)
                    }
                    val checklistReorderState = rememberReorderableLazyListState(
                        listState = checklistListState,
                        onMove = { from, to -> reorderMove(checklistItems, from, to, checklistListState)?.let { checklistItems = it } }
                    )

                    LazyColumn(
                        state = checklistReorderState.listState,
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
                                        .heightIn(min = 40.dp)
                                        .shadow(if (isDragging) 4.dp else 0.dp, RoundedCornerShape(6.dp))
                                        .background(C.Box),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.DragIndicator,
                                        contentDescription = tr("Drag to reorder"),
                                        tint = C.Line,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .detectReorder(checklistReorderState)
                                            .testTag("drag_handle_subtask_$index")
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (item.done) C.Green else Color.Transparent)
                                            .border(2.dp, if (item.done) C.Green else C.Line, RoundedCornerShape(7.dp))
                                            .clickable(role = Role.Checkbox) {
                                                checklistItems = checklistItems.map { if (it.id == item.id) it.copy(done = !it.done) else it }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (item.done) {
                                            Icon(Icons.Default.Check, contentDescription = null, tint = C.OnAccent, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    // Opti drawChecklist (app.js:6035): each row is a text <input> bound to
                                    // EDIT.checklist[i].text, so a saved subtask stays editable. Enter saves
                                    // the task (onSheetKeydown); blank rows are dropped at save.
                                    BasicTextField(
                                        value = item.text,
                                        onValueChange = { v -> checklistItems = checklistItems.map { if (it.id == item.id) it.copy(text = v) else it } },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            fontSize = 15.sp,
                                            color = if (item.done) C.Muted else C.Ink,
                                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                                        ),
                                        cursorBrush = SolidColor(C.Accent),
                                        keyboardOptions = OptiKeyboard.TextDone,
                                        keyboardActions = KeyboardActions(onDone = { saveNow() }),
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(vertical = 6.dp)
                                            .testTag("subtask_text_${item.id}")
                                    )

                                    IconButton(
                                        onClick = { checklistItems = checklistItems.filter { it.id != item.id } },
                                        modifier = Modifier.size(40.dp).testTag("delete_subtask_$index")
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = tr("Remove sub-task"), tint = C.Muted, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    // "+ Add item": the + adds the typed row; Enter adds it and saves the task.
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    addPendingSubtask()
                                    // Opti addSubtask (app.js:5937-5949) focuses the row just added so
                                    // typing goes on at once; here that row is this input.
                                    runCatching { subtaskFocus.requestFocus() }
                                }
                                .testTag("add_subtask_button"),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Icon(Icons.Default.Add, contentDescription = tr("Add sub-task"), tint = C.Accent, modifier = Modifier.size(20.dp))
                        }
                        BasicTextField(
                            value = newChecklistItemText,
                            onValueChange = { newChecklistItemText = it },
                            // Opti subtask rows are <input>s inside #sheet, so Enter there saves the
                            // task with the typed row (onSheetKeydown). Here the typed row is the
                            // pending text: saveNow adds it, then saves.
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 14.sp, color = C.Ink),
                            cursorBrush = SolidColor(C.Accent),
                            keyboardOptions = OptiKeyboard.TextDone,
                            keyboardActions = KeyboardActions(onDone = { saveNow() }),
                            decorationBox = { inner ->
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                    if (newChecklistItemText.isEmpty()) {
                                        Text(tr("Add item"), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = C.Accent)
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 8.dp)
                                .focusRequester(subtaskFocus)
                                .testTag("checklist_subtask_input")
                        )
                    }
                }
            }

            // 5. The purple settings block: sections separated by 1dp lines, no gaps.
            Column(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(C.Block)
                    .border(1.dp, C.Line, RoundedCornerShape(16.dp))
                    .animateContentSize()
            ) {
                // Every section but the first gets a divider above it. The first is the habit or
                // daily section, else Tags. (A mutable "first" flag breaks on partial recomposition.)
                val section: @Composable (Boolean, @Composable ColumnScope.() -> Unit) -> Unit = { divider, content ->
                    if (divider) HorizontalDivider(color = C.Line, thickness = 1.dp)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content
                    )
                }

                if (type == "habit") {
                    section(false) {
                        // Opti app.js:6279-6282: the + / − toggles; a changed counter only corrects the number.
                        SectionCaption(tr("Buttons and counters"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CounterTile(
                                positive = true,
                                on = habitUp != false,
                                count = editedCUp,
                                onToggle = { habitUp = !(habitUp != false) },
                                onDec = { if (editedCUp > 0) editedCUp-- },
                                onInc = { editedCUp++ },
                                modifier = Modifier.weight(1f)
                            )
                            CounterTile(
                                positive = false,
                                on = habitDown != false,
                                count = editedCDown,
                                onToggle = { habitDown = !(habitDown != false) },
                                onDec = { if (editedCDown > 0) editedCDown-- },
                                onInc = { editedCDown++ },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Counters reset"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = C.Ink, modifier = Modifier.weight(1f))
                            Segmented(
                                options = listOf("daily" to tr("reset|Daily"), "weekly" to tr("reset|Weekly"), "monthly" to tr("reset|Monthly")),
                                selected = resetFreq,
                                onSelect = { resetFreq = it },
                                tagPrefix = "reset_tab_",
                                compact = true
                            )
                        }
                    }
                }

                if (type == "daily") {
                    section(false) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SectionCaption(tr("Repeats"), Modifier.weight(1f))
                            Text(repeatSummary(repeatDays), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = C.Accent)
                        }
                        DayChips(repeatDays, { index ->
                            // Pad to 7 so a short stored repeat list cannot crash the toggle.
                            val newDays = MutableList(7) { repeatDays.getOrElse(it) { false } }
                            newDays[index] = !newDays[index]
                            repeatDays = newDays
                        }, tagPrefix = "repeat_day_")
                    }
                }

                section(type == "habit" || type == "daily") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SectionCaption(tr("Tags")) }
                        Text(tr("Long-press a tag to delete it"), fontSize = 11.sp, color = C.Muted)
                    }
                    TagsEditor(
                        availableTags = availableTags,
                        selectedTags = selectedTags,
                        onSelectedChange = { selectedTags = it },
                        onCreateTag = onCreateTag,
                        newTagId = newTagId,
                        onDeleteTag = onDeleteTag,
                    )
                }

                section(true) {
                    // WP-8.11: reminder editor (app.js:6039 drawReminderEditor)
                    ReminderSection(type = type, repeat = repeatDays, value = reminderDraft, onChange = { reminderDraft = it })
                }

                // Accordion rows (one open at a time).
                HorizontalDivider(color = C.Line, thickness = 1.dp)
                PropertyRow("difficulty", Icons.Outlined.StarOutline, tr("Difficulty"), difficultySummary(difficulty), true, openRow == "difficulty", { toggleRow("difficulty") }) {
                    Text(tr("Multiplies rewards & miss damage"), fontSize = 12.sp, color = C.Muted)
                    Segmented(
                        options = difficultyOptions(type),
                        selected = difficulty,
                        onSelect = { difficulty = it },
                        modifier = Modifier.fillMaxWidth(),
                        tagPrefix = "diff_tab_"
                    )
                }

                if (attachRepo != null) {
                    HorizontalDivider(color = C.Line, thickness = 1.dp)
                    PropertyRow("images", Icons.Outlined.Image, tr("Images"), imagesSummary(imageCount.size), imageCount.isNotEmpty(), openRow == "images", { toggleRow("images") }) {
                        // CR-KT-015: the "Images" strip.
                        AttachmentStrip(taskId = task?.id)
                    }
                }

                if (type == "habit") {
                    HorizontalDivider(color = C.Line, thickness = 1.dp)
                    PropertyRow("shortcut", Icons.Outlined.TouchApp, tr("Android shortcut"), shortcutSummary(quickLog), (quickLog ?: QuickLogMode.OFF) != QuickLogMode.OFF, openRow == "shortcut", { toggleRow("shortcut") }) {
                        QuickLogShortcutEditor(quickLog, { quickLog = it }, Modifier.testTag("quicklog_editor"))
                    }
                }
            }

            // 6. CR-KT-012: "History" opens the Activity tab filtered by this task.
            if (onHistory != null && isSaved) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            if (isDirtyNow()) { historyAfterDiscard = true; showDiscardConfirm = true } else onHistory()
                        }
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 14.dp)
                        .testTag("edit_history_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.History, contentDescription = null, tint = C.Muted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(tr("History"), color = C.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = C.Muted)
                }
            }

            // 7. Bottom bar: Delete (saved tasks) + a wide Save.
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSaved) {
                    OutlinedIconButton(
                        onClick = { showDeleteConfirm = true },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, C.Red),
                        colors = IconButtonDefaults.outlinedIconButtonColors(containerColor = Color.Transparent, contentColor = C.Red),
                        modifier = Modifier.width(56.dp).height(52.dp).testTag("delete_task_button")
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = tr("Delete"), tint = C.Red)
                    }
                }
                Button(
                    onClick = saveNow,
                    colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = C.OnAccent),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(52.dp).testTag("save_task_button_bottom")
                ) {
                    Text(tr("Save"), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                }
            }

            // Delete confirmation dialog
            if (showDeleteConfirm) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text(tr("Delete this task?")) },
                    text = { Text(tr("This cannot be undone.")) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showDeleteConfirm = false
                                onDelete()
                            },
                            modifier = Modifier.testTag("confirm_delete_task_button")
                        ) {
                            Text(tr("Delete"), color = C.Red)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDeleteConfirm = false }) {
                            Text(tr("Cancel"), color = C.Muted)
                        }
                    },
                    containerColor = C.SheetBg,
                    titleContentColor = C.Ink,
                    textContentColor = C.Muted
                )
            }

            // Unsaved-changes guard: reached from Cancel and system Back when the draft is dirty
            // (sheet drag/scrim are blocked silently by the sheetState gate above).
            if (showDiscardConfirm) {
                AlertDialog(
                    onDismissRequest = { showDiscardConfirm = false; historyAfterDiscard = false },
                    title = { Text(tr("Discard changes?")) },
                    text = { Text(tr("You have unsaved changes in this task.")) },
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
                            Text(tr("Save"), color = C.Accent)
                        }
                    },
                    dismissButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { showDiscardConfirm = false; historyAfterDiscard = false },
                                modifier = Modifier.testTag("discard_dialog_keep_editing_button")
                            ) {
                                Text(tr("Keep Editing"), color = C.Muted)
                            }
                            TextButton(
                                onClick = {
                                    showDiscardConfirm = false
                                    if (historyAfterDiscard) onHistory?.invoke() else onDismiss()
                                    historyAfterDiscard = false
                                },
                                modifier = Modifier.testTag("discard_dialog_discard_button")
                            ) {
                                Text(tr("Discard"), color = C.Red)
                            }
                        }
                    },
                    containerColor = C.SheetBg,
                    titleContentColor = C.Ink,
                    textContentColor = C.Muted
                )
            }
        }
    }
}

/** Header icon per task type: habit ±, daily repeat, to-do checkbox. */
private fun typeIcon(type: String): ImageVector = when (type) {
    "daily" -> Icons.Outlined.Repeat
    "todo" -> Icons.Outlined.CheckBox
    else -> Icons.Outlined.Exposure
}

/**
 * Habit "+ Positive" / "− Negative" tile: label + switch on top, − value + stepper below.
 * The stepper stays usable when the side is off (as before), only dimmed.
 */
@Composable
private fun CounterTile(
    positive: Boolean,
    on: Boolean,
    count: Int,
    onToggle: () -> Unit,
    onDec: () -> Unit,
    onInc: () -> Unit,
    modifier: Modifier,
) {
    val tone = if (positive) C.Green else C.Red
    val decrease = if (positive) tr("Decrease Up") else tr("Decrease Down")
    val increase = if (positive) tr("Increase Up") else tr("Increase Down")
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (on) C.Active else C.Box)
            .border(1.dp, if (on) tone else C.Line, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (positive) tr("+ Positive") else tr("− Negative"),
                fontSize = 13.sp,
                fontWeight = if (on) FontWeight.ExtraBold else FontWeight.Bold,
                color = if (on) tone else C.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            EditSwitch(
                checked = on,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag(if (positive) "habit_up_toggle" else "habit_down_toggle"),
                onColor = tone,
                compact = true
            )
        }
        Row(
            Modifier.fillMaxWidth().alpha(if (on) 1f else 0.45f),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StepButton(Icons.Default.Remove, decrease, onDec)
            Text("$count", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = C.Ink, textAlign = TextAlign.Center)
            StepButton(Icons.Default.Add, increase, onInc)
        }
    }
}

/** 32dp visual step button (#1D1233, line border, radius 9) inside a 44dp touch target. */
@Composable
private fun StepButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(C.Box)
                .border(1.dp, C.Line, RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = description, tint = C.Ink, modifier = Modifier.size(18.dp))
        }
    }
}

/** One accordion row: icon, label, value, chevron; tapping opens [content] below it. */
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
    Column(Modifier.fillMaxWidth().background(if (open) C.Active else Color.Transparent)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = 52.dp)
                .padding(horizontal = 14.dp)
                .testTag("edit_row_$key"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = C.Muted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, color = C.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(12.dp))
            Text(
                summary,
                color = if (on) C.Accent else C.Muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).testTag("edit_row_${key}_value")
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                if (open) Icons.Default.KeyboardArrowUp else Icons.Default.ChevronRight,
                contentDescription = null,
                tint = C.Muted,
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

/**
 * The Tags section body: tag chips (tap toggles, long-press asks to delete the tag everywhere),
 * a "+ New" chip, and the inline new-tag panel.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    var tagToDelete by remember { mutableStateOf<TagEntity?>(null) }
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

    val chipShape = RoundedCornerShape(16.dp)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        availableTags.forEach { tag ->
            val isSelected = holdsTag(selectedTags, tag)
            val tagColor = safeTagColor(tag.color)
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(chipShape)
                    .background(if (isSelected) tagColor.copy(alpha = 0x33 / 255f) else Color.Transparent)
                    .border(1.dp, if (isSelected) tagColor else C.Line, chipShape)
                    .semantics { toggleableState = ToggleableState(isSelected) }
                    .combinedClickable(
                        role = Role.Checkbox,
                        onLongClickLabel = tr("Delete tag"),
                        onLongClick = { tagToDelete = tag },
                        onClick = { onSelectedChange(toggleEditorTag(selectedTags, tag)) }
                    )
                    .padding(horizontal = 12.dp)
                    .testTag("task_tag_${tag.name}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = tag.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isSelected) C.Ink else C.Muted
                )
            }
        }
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(chipShape)
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        color = C.Accent,
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(16.dp.toPx() - stroke / 2),
                        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                    )
                }
                .clickable(role = Role.Button) { showNewTagInput = !showNewTagInput }
                .padding(horizontal = 12.dp)
                .testTag("toggle_new_tag_input_button"),
            contentAlignment = Alignment.Center
        ) {
            Text(if (showNewTagInput) tr("Close") else tr("+ New"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = C.Accent)
        }
    }

    if (showNewTagInput) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(C.Box)
                .border(1.dp, C.Line, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BasicTextField(
                value = newTagName,
                onValueChange = { newTagName = it },
                // Opti #eTagInput: Enter adds the tag and does not save the task (app.js:3313).
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = C.Ink),
                cursorBrush = SolidColor(C.Accent),
                keyboardOptions = OptiKeyboard.TextDone,
                keyboardActions = KeyboardActions(onDone = { addTagNow() }),
                decorationBox = { inner ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .border(1.dp, C.Line, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (newTagName.isEmpty()) Text(tr("New tag name"), fontSize = 14.sp, color = C.Muted.copy(alpha = 0.7f))
                        inner()
                    }
                },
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
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { newTagColor = colorHex },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color(android.graphics.Color.parseColor(colorHex)))
                                    .border(if (isSelected) 2.dp else 1.dp, if (isSelected) C.Ink else Color.Transparent, CircleShape)
                            )
                        }
                    }
                }

                Button(
                    onClick = { addTagNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = C.OnAccent),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 40.dp).testTag("create_tag_button")
                ) {
                    Text(tr("Add Tag"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    tagToDelete?.let { tag ->
        AlertDialog(
            onDismissRequest = { tagToDelete = null },
            title = { Text(tr("Delete tag \"{name}\"?", "name" to tag.name)) },
            text = { Text(tr("It is removed from all tasks.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        tagToDelete = null
                        onDeleteTag(tag.id, tag.name)
                        onSelectedChange(removeEditorTag(selectedTags, tag))
                    },
                    modifier = Modifier.testTag("confirm_delete_tag_button")
                ) { Text(tr("Delete"), color = C.Red) }
            },
            dismissButton = {
                TextButton(onClick = { tagToDelete = null }) { Text(tr("Cancel"), color = C.Muted) }
            },
            containerColor = C.SheetBg,
            titleContentColor = C.Ink,
            textContentColor = C.Muted
        )
    }
}
