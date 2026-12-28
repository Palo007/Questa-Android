package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.RpgEngine
import com.example.data.local.entities.CharacterEntity
import com.example.text.tr
import com.example.ui.theme.PrimaryNeon
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.visuals.jsNum

/** The Orb of Rebirth's question, with the new class to pick; the web's `openRebirth()`. */
@Composable
fun RebirthDialog(
    character: CharacterEntity,
    onConfirm: (cls: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val classes = RpgEngine.Rebirth.CLASSES
    var picked by rememberSaveable {
        mutableStateOf((classes.firstOrNull { it.first == character.cls } ?: classes.first()).first)
    }
    val cost = RpgEngine.rebirthCost(character.lvl)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("rebirth_dialog"),
        containerColor = SurfaceDark,
        titleContentColor = TextPrimary,
        textContentColor = TextPrimary,
        title = { Text(tr(RpgEngine.Rebirth.TITLE)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    tr("Level {level} becomes level 1, with 0 XP and full HP.", "level" to character.lvl) + "\n" +
                        tr("Your tasks, streaks, history, rewards and story stay.") +
                        if (cost > 0) "\n" + tr("It costs {cost} gold.", "cost" to jsNum(cost)) else ""
                )
                Spacer(Modifier.height(16.dp))
                Text(tr("Your new class"), fontWeight = FontWeight.Bold)
                Column(Modifier.selectableGroup()) {
                    classes.forEach { (cls, virtue) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(picked == cls, role = Role.RadioButton) { picked = cls }
                                .testTag("rebirth_$cls"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = picked == cls, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(tr(cls))
                            Spacer(Modifier.width(8.dp))
                            Text(tr(virtue), color = TextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(picked) }, modifier = Modifier.testTag("rebirth_confirm")) {
                Text(tr("Be reborn"), color = PrimaryNeon, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("rebirth_cancel")) {
                Text(tr("Cancel"), color = TextSecondary)
            }
        },
    )
}
