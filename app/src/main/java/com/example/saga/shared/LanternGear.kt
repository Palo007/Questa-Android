package com.example.saga.shared

import com.example.saga.GearInfo
import com.example.saga.SagaBook
import com.example.saga.SagaEngine
import com.example.saga.Virtue

/**
 * What the hero wears and how he looks. Pure: no clock. The same rules run in the web app; both are
 * checked by the vector file `gear.json`. The changes return null when they are not allowed.
 */
object LanternGear {
    /** In the order of the screens. */
    val SLOTS = listOf("hand", "off", "head", "cloak")

    /** The most that gear adds to one roll. */
    const val MAX = 2
    const val PRICE = 40
    const val ATTUNE = 20
    const val TEMPER = 80

    private const val OFFERED = 3
    private const val RARE_STAGES = 4L
    private const val RARE_ONE_IN = 6uL

    class Look(val values: IntRange, val default: Int)

    /** Hair 0 = none. */
    val LOOKS = linkedMapOf(
        "skin" to Look(1..6, 2),
        "hair" to Look(0..5, 1),
        "haircolor" to Look(1..6, 2),
        "face" to Look(1..3, 1),
    )

    /** What the Shade of [stage] left behind: the hero takes one. */
    data class Waiting(val stage: Long, val offer: List<GearInfo>)

    // ------------------------------------------------------------ reading

    /** The worn item of each slot that has one. */
    fun worn(game: LanternGame, book: SagaBook): Map<String, GearRow> {
        val worn = LinkedHashMap<String, GearRow>()
        for (slot in SLOTS) {
            val id = game.hero.firstOrNull { it.key == slot }?.virtue ?: continue
            val row = game.owned(id) ?: continue
            if (book.gearInfo(id)?.slot == slot) worn[slot] = row
        }
        return worn
    }

    fun bonus(game: LanternGame, book: SagaBook, virtue: String): Int {
        if (Virtue.of(virtue) == null) return 0
        return worn(game, book).values.filter { it.virtue == virtue }.sumOf { it.level }.coerceAtMost(MAX.toLong()).toInt()
    }

    /** Every look, at its default when nothing valid was chosen. */
    fun looks(game: LanternGame): Map<String, Int> = LOOKS.mapValues { (key, look) ->
        val chosen = game.hero.firstOrNull { it.key == key }?.virtue
        look.values.firstOrNull { it.toString() == chosen } ?: look.default
    }

    fun waiting(game: LanternGame, book: SagaBook): Waiting? {
        val picked = game.gear.mapTo(HashSet()) { it.stage }
        val stage = game.story.shades.filter { it.fellBy != null && it.stage !in picked }.minOfOrNull { it.stage } ?: return null
        return offer(game, book, stage).takeIf { it.isNotEmpty() }?.let { Waiting(stage, it) }
    }

    /** The same on every device: it depends only on the game's id, the stage and what is owned. */
    fun offer(game: LanternGame, book: SagaBook, stage: Long): List<GearInfo> {
        val start = "${game.gameId}:$stage:"
        val (rares, commons) = book.gear.filter { game.owned(it.id) == null }
            .map { it to rank(start + it.id) }
            .sortedWith(compareBy({ it.second }, { it.first.id }))
            .map { it.first }
            .partition { it.rare }
        val withRare = stage % RARE_STAGES == 0L || rank(start + "rare") % RARE_ONE_IN == 0uL
        val offer = mutableListOf<GearInfo>()
        if (withRare) rares.firstOrNull()?.let { offer += it }
        for (item in commons) if (offer.size < OFFERED && offer.none { it.slot == item.slot }) offer += item
        for (item in commons + rares) if (offer.size < OFFERED && item !in offer) offer += item
        return offer
    }

    /** FNV-1a over the UTF-8 bytes, then mixed. */
    fun rank(text: String): ULong {
        var hash = 0xcbf29ce484222325uL
        for (byte in text.encodeToByteArray()) hash = (hash xor byte.toUByte().toULong()) * 0x100000001b3uL
        return SagaEngine.mix(hash.toLong()).toULong()
    }

    // ------------------------------------------------------------ changes

    /** Takes one of the items the first waiting Shade left. */
    fun pick(game: LanternGame, book: SagaBook, itemId: String, now: Long): LanternGame? {
        val waiting = waiting(game, book) ?: return null
        val item = waiting.offer.firstOrNull { it.id == itemId } ?: return null
        return gained(game, book, item, if (item.rare) 2 else 1, waiting.stage, now)
    }

    fun buy(game: LanternGame, book: SagaBook, itemId: String, now: Long): LanternGame? {
        val item = shop(game, book).firstOrNull { it.id == itemId } ?: return null
        return gained(game, book, item, 1, 0, now)
    }

    /** Rare items are never sold. */
    fun shop(game: LanternGame, book: SagaBook): List<GearInfo> = book.gear.filter { !it.rare && game.owned(it.id) == null }

    fun attune(game: LanternGame, itemId: String, virtue: String, now: Long): LanternGame? {
        val row = game.owned(itemId) ?: return null
        if (Virtue.of(virtue) == null || row.virtue == virtue) return null
        return withRow(game, row.copy(virtue = virtue), now)
    }

    fun temper(game: LanternGame, itemId: String, now: Long): LanternGame? {
        val row = game.owned(itemId) ?: return null
        return if (row.level == 1L) withRow(game, row.copy(level = 2), now) else null
    }

    /** [itemId] "" = take off. */
    fun wear(game: LanternGame, book: SagaBook, slot: String, itemId: String, now: Long): LanternGame? {
        if (slot !in SLOTS) return null
        if (itemId.isNotEmpty() && (game.owned(itemId) == null || book.gearInfo(itemId)?.slot != slot)) return null
        return withHero(game, slot, itemId, now)
    }

    fun look(game: LanternGame, key: String, value: String, now: Long): LanternGame? {
        val look = LOOKS[key] ?: return null
        return if (look.values.any { it.toString() == value }) withHero(game, key, value, now) else null
    }

    private fun LanternGame.owned(itemId: String): GearRow? = gear.firstOrNull { it.item == itemId }

    /** A new item is put on when its slot is empty. */
    private fun gained(game: LanternGame, book: SagaBook, item: GearInfo, level: Long, stage: Long, now: Long): LanternGame {
        val got = withRow(game, GearRow(item.id, item.virtue, level, now, stage), now)
        return if (item.slot in worn(game, book)) got else withHero(got, item.slot, item.id, now)
    }

    private fun withRow(game: LanternGame, row: GearRow, now: Long): LanternGame {
        val stamped = row.copy(at = later(now, game.owned(row.item)?.at))
        return game.copy(gear = game.gear.filter { it.item != row.item } + stamped, saved = now).sorted()
    }

    private fun withHero(game: LanternGame, key: String, value: String, now: Long): LanternGame {
        val at = later(now, game.hero.firstOrNull { it.key == key }?.at)
        return game.copy(hero = game.hero.filter { it.key != key } + LanternLink(key, value, at), saved = now).sorted()
    }

    /** After the old time, so that a slow clock does not lose the change in a merge. */
    private fun later(now: Long, had: Long?): Long = maxOf(now, (had ?: -1L) + 1)
}
