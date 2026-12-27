package com.example.saga.shared

import com.example.saga.GearInfo
import com.example.saga.SagaBook
import com.example.saga.SagaEngine
import com.example.saga.Virtue

/**
 * What the hero wears and how he looks. Pure: no clock. The same rules run in the web app; both are
 * checked by the vector files `gear.json` and `packs-gear.json`. The changes return null when they are not allowed.
 *
 * Items lie in the pack they come from; outside of it an item is named by its [ref]. `books` = pack id to book, only of the
 * packs whose files are on this device. A pack that is off or has no book here shows, gives and sells nothing.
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
        "face" to Look(1..5, 1),
    )

    /** What the Shade of [stage] in [pack] left behind: the hero takes one. */
    data class Waiting(val pack: String, val stage: Long, val offer: List<GearInfo>)

    data class Owned(val pack: String, val info: GearInfo, val row: GearRow) {
        val ref: String get() = ref(pack, info.id)
    }

    // ------------------------------------------------------------ reading

    /** The packs that are on and have a book here, by id. */
    private fun shown(game: LanternGame, books: Map<String, SagaBook>): List<Pair<LanternPack, SagaBook>> =
        game.packs.filter { it.on }.mapNotNull { pack -> books[pack.id]?.let { pack to it } }

    /** Without items the book does not know. */
    fun owned(game: LanternGame, books: Map<String, SagaBook>): List<Owned> = shown(game, books).flatMap { (pack, book) ->
        pack.gear.mapNotNull { row -> book.gearInfo(row.item)?.let { Owned(pack.id, it, row) } }
    }

    /** The worn item of each slot that has one. */
    fun worn(game: LanternGame, books: Map<String, SagaBook>): Map<String, Owned> {
        val owned = owned(game, books)
        val worn = LinkedHashMap<String, Owned>()
        for (slot in SLOTS) {
            val ref = game.hero.firstOrNull { it.key == slot }?.virtue ?: continue
            worn[slot] = owned.firstOrNull { it.ref == ref && it.info.slot == slot } ?: continue
        }
        return worn
    }

    /** At most [MAX] for all packs together. */
    fun bonus(game: LanternGame, books: Map<String, SagaBook>, virtue: String): Int {
        if (Virtue.of(virtue) == null) return 0
        return worn(game, books).values.filter { it.row.virtue == virtue }.sumOf { it.row.level }.coerceAtMost(MAX.toLong()).toInt()
    }

    /** Every look, at its default when nothing valid was chosen. */
    fun looks(game: LanternGame): Map<String, Int> = LOOKS.mapValues { (key, look) ->
        val chosen = game.hero.firstOrNull { it.key == key }?.virtue
        look.values.firstOrNull { it.toString() == chosen } ?: look.default
    }

    /** One at a time: the active story first, then by pack id, then by stage. */
    fun waiting(game: LanternGame, books: Map<String, SagaBook>): Waiting? {
        val active = game.activePack()?.id
        for ((pack, book) in shown(game, books).sortedWith(compareBy({ it.first.id != active }, { it.first.id }))) {
            val picked = pack.gear.mapTo(HashSet()) { it.stage }
            val fallen = pack.story?.shades.orEmpty().filter { it.fellBy != null && it.stage !in picked }
            val stage = fallen.minOfOrNull { it.stage } ?: continue
            // Empty for one stage = empty for all: everything is owned.
            val offer = offer(game, book, pack.id, stage)
            if (offer.isNotEmpty()) return Waiting(pack.id, stage, offer)
        }
        return null
    }

    /** The same on every device: it depends only on the game's id, the stage and what is owned of this pack. */
    fun offer(game: LanternGame, book: SagaBook, pack: String, stage: Long): List<GearInfo> {
        val start = "${game.gameId}:$stage:"
        val (rares, commons) = notOwned(game, book, pack)
            .map { it to rank(start + ref(pack, it.id)) }
            .sortedWith(compareBy({ it.second }, { it.first.id }))
            .map { it.first }
            .partition { it.rare }
        val withRare = stage % RARE_STAGES == 0L || rank(start + ref(pack, "rare")) % RARE_ONE_IN == 0uL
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

    /** Takes one of the items the first waiting Shade left. [itemId] = the bare id in its pack. */
    fun pick(game: LanternGame, books: Map<String, SagaBook>, itemId: String, now: Long): LanternGame? {
        val waiting = waiting(game, books) ?: return null
        val item = waiting.offer.firstOrNull { it.id == itemId } ?: return null
        return gained(game, books, waiting.pack, item, if (item.rare) 2 else 1, waiting.stage, now)
    }

    /** [itemId] = the bare id in [pack]. */
    fun buy(game: LanternGame, books: Map<String, SagaBook>, pack: String, itemId: String, now: Long): LanternGame? {
        val item = shop(game, books, pack).firstOrNull { it.id == itemId } ?: return null
        return gained(game, books, pack, item, 1, 0, now)
    }

    /** What [pack] sells. Rare items are never sold. */
    fun shop(game: LanternGame, books: Map<String, SagaBook>, pack: String): List<GearInfo> {
        val book = books[pack]
        if (book == null || game.pack(pack)?.on != true) return emptyList()
        return notOwned(game, book, pack).filter { !it.rare }
    }

    fun attune(game: LanternGame, books: Map<String, SagaBook>, ref: String, virtue: String, now: Long): LanternGame? {
        val (pack, row) = find(game, books, ref) ?: return null
        if (Virtue.of(virtue) == null || row.virtue == virtue) return null
        return withRow(game, pack, row.copy(virtue = virtue), now)
    }

    fun temper(game: LanternGame, books: Map<String, SagaBook>, ref: String, now: Long): LanternGame? {
        val (pack, row) = find(game, books, ref) ?: return null
        return if (row.level == 1L) withRow(game, pack, row.copy(level = 2), now) else null
    }

    /** [ref] "" = take off. */
    fun wear(game: LanternGame, books: Map<String, SagaBook>, slot: String, ref: String, now: Long): LanternGame? {
        if (slot !in SLOTS) return null
        if (ref.isNotEmpty() && owned(game, books).none { it.ref == ref && it.info.slot == slot }) return null
        return withHero(game, slot, ref, now)
    }

    fun look(game: LanternGame, key: String, value: String, now: Long): LanternGame? {
        val look = LOOKS[key] ?: return null
        return if (look.values.any { it.toString() == value }) withHero(game, key, value, now) else null
    }

    private fun notOwned(game: LanternGame, book: SagaBook, pack: String): List<GearInfo> {
        val had = game.pack(pack)?.gear.orEmpty().mapTo(HashSet()) { it.item }
        return book.gear.filter { it.id !in had }
    }

    /** The owned item in a pack that is on and has a book here, also when the book does not know the item. */
    private fun find(game: LanternGame, books: Map<String, SagaBook>, ref: String): Pair<LanternPack, GearRow>? {
        for ((pack, _) in shown(game, books)) {
            pack.gear.firstOrNull { ref(pack.id, it.item) == ref }?.let { return pack to it }
        }
        return null
    }

    /** A new item is put on when its slot is empty. */
    private fun gained(
        game: LanternGame,
        books: Map<String, SagaBook>,
        packId: String,
        item: GearInfo,
        level: Long,
        stage: Long,
        now: Long,
    ): LanternGame? {
        val pack = game.pack(packId) ?: return null
        val got = withRow(game, pack, GearRow(item.id, item.virtue, level, now, stage), now)
        return if (item.slot in worn(game, books)) got else withHero(got, item.slot, ref(packId, item.id), now)
    }

    private fun withRow(game: LanternGame, pack: LanternPack, row: GearRow, now: Long): LanternGame {
        val stamped = row.copy(at = later(now, pack.gear.firstOrNull { it.item == row.item }?.at))
        val gear = pack.gear.filter { it.item != row.item } + stamped
        return game.withPack(pack.copy(gear = gear)).copy(saved = now).sorted()
    }

    private fun withHero(game: LanternGame, key: String, value: String, now: Long): LanternGame {
        val at = later(now, game.hero.firstOrNull { it.key == key }?.at)
        return game.copy(hero = game.hero.filter { it.key != key } + LanternLink(key, value, at), saved = now).sorted()
    }

    /** After the old time, so that a slow clock does not lose the change in a merge. */
    private fun later(now: Long, had: Long?): Long = maxOf(now, (had ?: -1L) + 1)
}
