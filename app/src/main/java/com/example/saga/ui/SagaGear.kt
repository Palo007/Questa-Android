package com.example.saga.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.saga.GearInfo
import com.example.saga.GearPick
import com.example.saga.GearView
import com.example.saga.HeroLook
import com.example.saga.OwnedGear
import com.example.saga.SagaView
import com.example.saga.Virtue
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGear
import com.example.saga.shared.ref
import com.example.saga.shared.splitRef
import com.example.ui.theme.OptiRootTokens
import com.example.ui.theme.OptiSelectorTokens
import com.example.ui.theme.PrimaryNeon
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.visuals.OptiDims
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
    val words = sagaWords(view.pack)
    val say = screenText(words)
    fun ask(next: Asked) {
        if (gear.gold < gear.costOf(next.payment)) actions.say(say("Not enough gold")) else asked = next
    }

    val files = packFiles()
    val stories = LocalStories.current

    SagaHeading(say("Gear"))
    HeroFigure(gear)
    val bonus = Virtue.entries.filter { (gear.bonus[it] ?: 0) > 0 }.joinToString(", ") { "${say(it.label)} +${gear.bonus[it]}" }
    Text(
        say("Your gear on a roll: {bonus}", "bonus" to bonus.ifEmpty { say("Nothing yet") }),
        color = OptiRootTokens.Ink,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.testTag("saga_gear_bonus"),
    )
    SagaNote(say("Your gold: {gold}", "gold" to jsNum(floor(gear.gold * 100) / 100)), Modifier.testTag("saga_gear_gold"))
    LookPart(gear.hero, actions.look)
    gear.waiting?.let { PickCard(it, actions.pickGear) }

    SagaHeading(say("Worn and carried"))
    if (gear.owned.isEmpty()) SagaNote(say("Nothing yet. A fallen {opponent} leaves something behind."))
    gear.owned.forEach { (slot, items) ->
        SagaNote(SLOT_LABELS[slot]?.let { say(it) }.orEmpty())
        items.forEach { item ->
            key(item.ref) {
                val open = forge == item.ref
                val from = when (item.pack) {
                    view.pack -> null
                    LANTERN_ROAD -> say("The Lantern Road")
                    else -> files?.info?.invoke(item.pack)?.manifest?.title
                }?.let { fallback ->
                    // The list of stories has the title as it is shown.
                    stories.firstOrNull { it.id == item.pack }?.shownTitle(say)?.first ?: fallback
                }
                InStory(item.pack) {
                    OwnedCard(gear, item, from, actions.wearGear, open, paying, { forge = if (open) null else item.ref }, ::ask)
                }
            }
        }
    }

    SagaHeading(say("For gold"))
    Fold(say("See what is for sale"), "saga_shop", shopOpen) { shopOpen = !shopOpen }
    if (shopOpen) {
        if (gear.shop.isEmpty()) SagaNote(say("Nothing left to buy."))
        gear.shop.forEach { (pack, item) ->
            val ref = ref(pack, item.id)
            key(ref) {
                SagaCard {
                    InStory(pack) { ItemPart(pack, item, item.virtue, 1) }
                    SagaNote(say("{price} gold", "price" to gear.price))
                    val spoken = say("Buy {item} for {price} gold", "item" to item.name, "price" to gear.price)
                    ItemButton(say("Buy"), spoken, "saga_buy_$ref", !paying) {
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
    val spoken = heroDescription(screenText(), gear)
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

internal fun heroDescription(say: ScreenText, gear: GearView): String {
    val names = LanternGear.SLOTS.flatMap { gear.owned[it].orEmpty() }.filter { it.worn }.map { it.info.name }
    return if (names.isEmpty()) say("Your hero") else say("Your hero, wearing {items}", "items" to names.joinToString(", "))
}

/** What a fallen Shade left: on the road and on the gear page. */
@Composable
internal fun PickCard(pick: GearPick, onTake: (pack: String, stage: Long, itemId: String) -> Unit) {
    val say = screenText(sagaWords(pick.pack))
    SagaCard(Modifier.testTag("saga_pick"), border = OptiRootTokens.Gold) {
        InStory(pick.pack) {
            val name = story(pick.shadeName)
            val line = if (pick.items.size == 3) say.styled("{name} left something behind. Pick one of three.", "name" to name)
            else say.styled("{name} left something behind. Pick one.", "name" to name)
            Text(line, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        }
        pick.items.forEach { item ->
            key(item.id) {
                InStory(pick.pack) { ItemPart(pick.pack, item, item.virtue, if (item.rare) LanternGear.MAX.toLong() else 1) }
                val spoken = say("Take this one: {item}", "item" to item.name)
                ItemButton(say("Take this one"), spoken, "saga_take_${item.id}") { onTake(pick.pack, pick.stage, item.id) }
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
    val say = screenText()
    SagaCard(Modifier.testTag("saga_owned_$ref")) {
        ItemPart(item.pack, info, row.virtue, row.level)
        from?.let { SagaNote(say.styled("From {title}", "title" to story(it))) }
        if (item.worn) {
            SagaNote(say("Worn"))
            ItemButton(say("Take off"), say("Take off: {item}", "item" to info.name), "saga_wear_$ref") { onWear(info.slot, null) }
        } else {
            ItemButton(say("Wear"), say("Wear: {item}", "item" to info.name), "saga_wear_$ref") { onWear(info.slot, ref) }
        }
        Fold(say("At the forge"), "saga_forge_$ref", forgeOpen, say("At the forge: {item}", "item" to info.name), onForge)
        if (forgeOpen) {
            SagaNote(say("Change its virtue: {price} gold", "price" to gear.attunePrice))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Virtue.entries.filter { it.id != row.virtue }.forEach { v ->
                    val virtue = say(v.label)
                    ItemButton(
                        virtue,
                        say("Change {item} to {virtue} for {price} gold", "item" to info.name, "virtue" to virtue,
                            "price" to gear.attunePrice),
                        "saga_attune_${ref}_${v.id}",
                        !paying,
                    ) { onAsk(Asked(Payment.ATTUNE, ref, v.id)) }
                }
            }
            if (row.level == 1L) {
                ItemButton(
                    say("Temper to +2: {price} gold", "price" to gear.temperPrice),
                    say("Temper {item} to +2 for {price} gold", "item" to info.name, "price" to gear.temperPrice),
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
    val say = screenText()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ItemPicture(pack, info.id, virtue, level, Modifier.size(72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(story(info.name), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            val gives = Virtue.of(virtue)?.let { "${say(it.label)} +$level" } ?: say("No bonus")
            SagaNote(if (info.rare) say("{bonus}, rare", "bonus" to gives) else gives)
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
private fun Fold(text: String, tag: String, open: Boolean, spoken: String = text, onClick: () -> Unit) {
    val say = screenText()
    val state = if (open) say("Open") else say("Closed")
    SagaButton(
        text,
        onClick,
        Modifier.fillMaxWidth().testTag(tag).semantics {
            contentDescription = spoken
            stateDescription = state
        },
        primary = false,
    )
}

@Composable
private fun LookPart(hero: HeroLook, onLook: (key: String, value: Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val say = screenText()
    Fold(say("Change your look"), "saga_look", open) { open = !open }
    if (!open) return
    LookRows(hero, rememberHeroArt(), onLook)
}

/** One row of six for each look. Each choice is the head of the hero with that one thing changed, without gear. */
@Composable
internal fun LookRows(hero: HeroLook, art: HeroArt?, onLook: (key: String, value: Int) -> Unit) {
    val say = screenText()
    val chosen = LanternGear.LOOKS.mapValues { (key, look) -> hero.looks[key] ?: look.default }
    LanternGear.LOOKS.forEach { (key, look) ->
        SagaNote(LOOK_LABELS[key]?.let { say(it) }.orEmpty())
        // No space between the cells: each keeps half of the gap itself, so all of it can be tapped.
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            look.values.forEach { value ->
                // A hero without hair borrows the first hair to show the colours on.
                val bald = key == "haircolor" && chosen["hair"] == 0
                val shown = chosen + (if (bald) mapOf("hair" to 1) else emptyMap()) + (key to value)
                LookChoice(
                    key, value, look.values.last, chosen[key] == value, art, HeroLook(hero.classId, looks = shown),
                    Modifier.weight(1f),
                ) { onLook(key, value) }
            }
        }
    }
}

/** A small picture of [shown]; until the drawing is here its number. */
@Composable
private fun LookChoice(
    key: String,
    value: Int,
    last: Int,
    selected: Boolean,
    art: HeroArt?,
    shown: HeroLook,
    modifier: Modifier,
    onPick: () -> Unit,
) {
    val none = key == "hair" && value == 0
    val say = screenText()
    val label = if (none) say("None") else "$value"
    val name = LOOK_LABELS[key]?.let { say(it) }.orEmpty()
    val spoken = if (none) say("{look}: None", "look" to name)
    else say("{look} {value} of {last}", "look" to name, "value" to value, "last" to last)
    Box(
        modifier
            .testTag("saga_look_${key}_$value")
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
            .semantics { contentDescription = spoken },
    ) {
        Box(
            Modifier
                .padding(3.dp)
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(CardShape)
                .background(OptiRootTokens.Panel)
                .border(
                    if (selected) 2.dp else OptiDims.CARD_BORDER.dp,
                    if (selected) OptiRootTokens.Accent else OptiRootTokens.Line,
                    CardShape,
                )
                .padding(3.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (art != null) {
                LookPicture(
                    art, shown, if (key == "face") HERO_CLOSE else HERO_FACE,
                    Modifier.fillMaxWidth().aspectRatio(1f).testTag("saga_look_picture_${key}_$value"),
                )
            } else {
                Text(label, color = OptiRootTokens.Ink, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
        if (selected) CheckMark(Modifier.align(Alignment.TopEnd).testTag("saga_look_mark_${key}_$value"))
    }
}

/** The round mark of the chosen tile. Drawn, so it says nothing: the choice is already read as selected. */
@Composable
private fun CheckMark(modifier: Modifier) {
    Canvas(modifier.size(18.dp)) {
        drawCircle(OptiRootTokens.Accent)
        val tick = Path().apply {
            moveTo(size.width * 0.27f, size.height * 0.52f)
            lineTo(size.width * 0.43f, size.height * 0.68f)
            lineTo(size.width * 0.74f, size.height * 0.34f)
        }
        drawPath(tick, OptiSelectorTokens.ToastBg, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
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
    val say = screenText()
    val question = when (asked.payment) {
        Payment.BUY -> say("Buy {item} for {price} gold?", "item" to name, "price" to cost)
        Payment.ATTUNE -> say(
            "Change {item} to {virtue} for {price} gold?",
            "item" to name, "virtue" to say(virtueLabel(asked.virtue)), "price" to cost,
        )
        Payment.TEMPER -> say("Temper {item} to +2 for {price} gold?", "item" to name, "price" to cost)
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
                Text(say("Yes"), color = PrimaryNeon, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onNo, modifier = Modifier.heightIn(min = 48.dp).testTag("saga_pay_no")) {
                Text(say("Cancel"), color = TextSecondary)
            }
        },
    )
}
