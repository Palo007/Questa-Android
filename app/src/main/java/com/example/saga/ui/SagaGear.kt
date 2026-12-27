package com.example.saga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.saga.GearInfo
import com.example.saga.GearPick
import com.example.saga.GearView
import com.example.saga.OwnedGear
import com.example.saga.SagaView
import com.example.saga.Virtue
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGear
import com.example.saga.shared.ref
import com.example.saga.shared.splitRef
import com.example.ui.theme.OptiRootTokens
import com.example.ui.theme.PrimaryNeon
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.visuals.jsNum
import java.io.Serializable
import kotlin.math.floor

private val SLOT_LABELS = mapOf("hand" to "Hand", "off" to "Off hand", "head" to "Head", "cloak" to "Cloak")
private val LOOK_LABELS = mapOf("skin" to "Skin", "hair" to "Hair", "haircolor" to "Hair colour", "face" to "Face")

private enum class Payment { BUY, ATTUNE, TEMPER }

/** A payment that waits for its yes. Serializable: the question stays through a rotation. */
/** [ref] names the item, owned or for sale. */
private data class Asked(val payment: Payment, val ref: String, val virtue: String = "") : Serializable

/** What the hero wears and owns. [paying]: a payment runs, so no other one can start. */
@Composable
internal fun GearPage(view: SagaView, actions: SagaActions, paying: Boolean) {
    val gear = view.gear
    var asked by rememberSaveable { mutableStateOf<Asked?>(null) }
    var shopOpen by rememberSaveable { mutableStateOf(false) }
    var forge by rememberSaveable { mutableStateOf<String?>(null) }
    fun ask(next: Asked) {
        if (gear.gold < gear.costOf(next.payment)) actions.say("Not enough gold") else asked = next
    }

    val words = sagaWords(view.pack)
    val files = packFiles()
    val stories = LocalStories.current

    SagaHeading("Gear")
    HeroFigure(gear)
    val bonus = Virtue.entries.filter { (gear.bonus[it] ?: 0) > 0 }.joinToString(", ") { "${it.label} +${gear.bonus[it]}" }
    Text(
        "Your gear on a roll: ${bonus.ifEmpty { "Nothing yet" }}",
        color = OptiRootTokens.Ink,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("saga_gear_bonus"),
    )
    SagaNote("Your gold: ${jsNum(floor(gear.gold * 100) / 100)}", Modifier.testTag("saga_gear_gold"))
    LookPart(gear.hero.looks, actions.look)
    gear.waiting?.let { PickCard(it, actions.pickGear) }

    SagaHeading("Worn and carried")
    if (gear.owned.isEmpty()) SagaNote("Nothing yet. A fallen ${words.opponent} leaves something behind.")
    gear.owned.forEach { (slot, items) ->
        SagaNote(SLOT_LABELS[slot].orEmpty())
        items.forEach { item ->
            key(item.ref) {
                val open = forge == item.ref
                val from = when (item.pack) {
                    view.pack -> null
                    LANTERN_ROAD -> "The Lantern Road"
                    else -> files?.info?.invoke(item.pack)?.manifest?.title
                }?.let { english ->
                    // The list of stories has the title as it is shown.
                    stories.firstOrNull { it.id == item.pack }?.title ?: english
                }
                InStory(item.pack) {
                    OwnedCard(gear, item, from, actions.wearGear, open, paying, { forge = if (open) null else item.ref }, ::ask)
                }
            }
        }
    }

    SagaHeading("For gold")
    Fold("See what is for sale", "saga_shop", shopOpen) { shopOpen = !shopOpen }
    if (shopOpen) {
        if (gear.shop.isEmpty()) SagaNote("Nothing left to buy.")
        gear.shop.forEach { (pack, item) ->
            val ref = ref(pack, item.id)
            key(ref) {
                SagaCard {
                    InStory(pack) { ItemPart(pack, item, item.virtue, 1) }
                    SagaNote("${gear.price} gold")
                    ItemButton("Buy", "Buy ${item.name} for ${gear.price} gold", "saga_buy_$ref", !paying) {
                        ask(Asked(Payment.BUY, ref))
                    }
                }
            }
        }
    }

    asked?.let { payment ->
        PaymentQuestion(gear, payment, { asked = null }) {
            // Read again: a second tap on Yes finds nothing left to pay.
            if (asked != null) {
                asked = null
                when (payment.payment) {
                    Payment.BUY -> splitRef(payment.ref).let { (pack, item) -> actions.buyGear(pack, item) }
                    Payment.ATTUNE -> actions.attuneGear(payment.ref, payment.virtue)
                    Payment.TEMPER -> actions.temperGear(payment.ref)
                }
            }
        }
    }
}

private fun GearView.costOf(payment: Payment): Int = when (payment) {
    Payment.BUY -> price
    Payment.ATTUNE -> attunePrice
    Payment.TEMPER -> temperPrice
}

/** The drawn hero; nothing without the drawings. */
@Composable
internal fun HeroFigure(gear: GearView) {
    if (rememberHeroArt() == null) return
    val spoken = heroDescription(gear)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        HeroPicture(
            gear.hero,
            Modifier
                .size(176.dp, 220.dp)
                .testTag("saga_figure")
                .semantics {
                    contentDescription = spoken
                    role = Role.Image
                },
        )
    }
}

internal fun heroDescription(gear: GearView): String {
    val names = LanternGear.SLOTS.flatMap { gear.owned[it].orEmpty() }.filter { it.worn }.map { it.info.name }
    return if (names.isEmpty()) "Your hero" else "Your hero, wearing ${names.joinToString(", ")}"
}

/** What a fallen Shade left: on the road and on the gear page. */
@Composable
internal fun PickCard(pick: GearPick, onTake: (pack: String, stage: Long, itemId: String) -> Unit) {
    SagaCard(Modifier.testTag("saga_pick"), border = OptiRootTokens.Gold) {
        val how = if (pick.items.size == 3) "Pick one of three." else "Pick one."
        InStory(pick.pack) {
            Text(story(pick.shadeName, after = " left something behind. $how"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        }
        pick.items.forEach { item ->
            key(item.id) {
                InStory(pick.pack) { ItemPart(pick.pack, item, item.virtue, if (item.rare) LanternGear.MAX.toLong() else 1) }
                ItemButton("Take this one", "Take this one: ${item.name}", "saga_take_${item.id}") { onTake(pick.pack, pick.stage, item.id) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OwnedCard(
    gear: GearView,
    item: OwnedGear,
    /** The title of its story, when that is not the active one. */
    from: String?,
    onWear: (slot: String, ref: String?) -> Unit,
    forgeOpen: Boolean,
    paying: Boolean,
    onForge: () -> Unit,
    onAsk: (Asked) -> Unit,
) {
    val info = item.info
    val row = item.row
    val ref = item.ref
    SagaCard(Modifier.testTag("saga_owned_$ref")) {
        ItemPart(item.pack, info, row.virtue, row.level)
        from?.let { SagaNote(story(it, before = "From ")) }
        if (item.worn) {
            SagaNote("Worn")
            ItemButton("Take off", "Take off: ${info.name}", "saga_wear_$ref") { onWear(info.slot, null) }
        } else {
            ItemButton("Wear", "Wear: ${info.name}", "saga_wear_$ref") { onWear(info.slot, ref) }
        }
        Fold("At the forge", "saga_forge_$ref", forgeOpen, "At the forge: ${info.name}", onForge)
        if (forgeOpen) {
            SagaNote("Change its virtue: ${gear.attunePrice} gold")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Virtue.entries.filter { it.id != row.virtue }.forEach { v ->
                    ItemButton(
                        v.label,
                        "Change ${info.name} to ${v.label} for ${gear.attunePrice} gold",
                        "saga_attune_${ref}_${v.id}",
                        !paying,
                    ) { onAsk(Asked(Payment.ATTUNE, ref, v.id)) }
                }
            }
            if (row.level == 1L) {
                ItemButton(
                    "Temper to +2: ${gear.temperPrice} gold",
                    "Temper ${info.name} to +2 for ${gear.temperPrice} gold",
                    "saga_temper_$ref",
                    !paying,
                ) { onAsk(Asked(Payment.TEMPER, ref)) }
            }
        }
    }
}

/** Picture, name, what it gives and its line. */
@Composable
private fun ItemPart(pack: String, info: GearInfo, virtue: String, level: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ItemPicture(pack, info.id, virtue, level, Modifier.size(72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(story(info.name), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            val gives = Virtue.of(virtue)?.let { "${it.label} +$level" } ?: "No bonus"
            SagaNote(if (info.rare) "$gives, rare" else gives)
        }
    }
    SagaBody(story(info.text))
}

/** [spoken] names the item too: many of these buttons look the same. */
@Composable
private fun ItemButton(text: String, spoken: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) =
    SagaButton(text, onClick, Modifier.testTag(tag).semantics { contentDescription = spoken }, enabled = enabled, primary = false)

/** Opens and closes the part below it. */
@Composable
private fun Fold(text: String, tag: String, open: Boolean, spoken: String = text, onClick: () -> Unit) = SagaButton(
    text,
    onClick,
    Modifier.fillMaxWidth().testTag(tag).semantics {
        contentDescription = spoken
        stateDescription = if (open) "Open" else "Closed"
    },
    primary = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LookPart(looks: Map<String, Int>, onLook: (key: String, value: Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Fold("Change your look", "saga_look", open) { open = !open }
    if (!open) return
    val art = rememberHeroArt()
    LanternGear.LOOKS.forEach { (key, look) ->
        SagaNote(LOOK_LABELS[key].orEmpty())
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.selectableGroup(),
        ) {
            look.values.forEach { value ->
                val colors = when (key) {
                    "skin" -> art?.skin
                    "haircolor" -> art?.hair
                    else -> null
                }
                LookChoice(key, value, look.values.last, (looks[key] ?: look.default) == value, colors?.get(value.toString())?.first()) {
                    onLook(key, value)
                }
            }
        }
    }
}

@Composable
private fun LookChoice(key: String, value: Int, last: Int, selected: Boolean, swatch: Color?, onPick: () -> Unit) {
    val none = key == "hair" && value == 0
    val label = if (none) "None" else "$value"
    val spoken = LOOK_LABELS[key] + if (none) ": None" else " $value of $last"
    Row(
        Modifier
            .testTag("saga_look_${key}_$value")
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .semantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        if (swatch != null) {
            Box(
                Modifier
                    .size(24.dp)
                    .background(swatch, CircleShape)
                    .border(if (selected) 2.dp else 1.dp, if (selected) OptiRootTokens.Gold else OptiRootTokens.Line, CircleShape),
            )
        }
        Text(
            if (selected) "[$label]" else label,
            color = if (selected) OptiRootTokens.Gold else OptiRootTokens.Muted,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** Asks once before any gold is spent. Looks like the question of the Orb of Rebirth. */
@Composable
private fun PaymentQuestion(gear: GearView, asked: Asked, onNo: () -> Unit, onYes: () -> Unit) {
    val item = if (asked.payment == Payment.BUY) {
        gear.shop.firstOrNull { ref(it.pack, it.info.id) == asked.ref }?.info
    } else {
        gear.owned.values.flatten().firstOrNull { it.ref == asked.ref }?.info
    }
    // Gone meanwhile, as after a sync.
    val name = item?.name ?: return
    val cost = gear.costOf(asked.payment)
    val question = when (asked.payment) {
        Payment.BUY -> "Buy $name for $cost gold?"
        Payment.ATTUNE -> "Change $name to ${virtueLabel(asked.virtue)} for $cost gold?"
        Payment.TEMPER -> "Temper $name to +2 for $cost gold?"
    }
    AlertDialog(
        onDismissRequest = onNo,
        modifier = Modifier.testTag("saga_pay"),
        containerColor = SurfaceDark,
        titleContentColor = TextPrimary,
        textContentColor = TextPrimary,
        title = { Text(name) },
        text = { Text(question) },
        confirmButton = {
            TextButton(onClick = onYes, modifier = Modifier.heightIn(min = 48.dp).testTag("saga_pay_yes")) {
                Text("Yes", color = PrimaryNeon, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onNo, modifier = Modifier.heightIn(min = 48.dp).testTag("saga_pay_no")) {
                Text("Cancel", color = TextSecondary)
            }
        },
    )
}
