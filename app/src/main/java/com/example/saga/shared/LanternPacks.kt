package com.example.saga.shared

import com.example.saga.SagaEngine
import java.time.ZoneId

/**
 * Story packages in the game: what install, uninstall, forget, restart and replace do to it. Pure: the time comes in.
 * The changes return the same game when there is nothing to change.
 */

// ------------------------------------------------------------ reading

/** Name of a stage or item in the whole game: plain for the Lantern Road, else "pack:x". */
fun ref(pack: String, x: String): String = if (pack == LANTERN_ROAD) x else "$pack:$x"

fun ref(pack: String, stage: Long): String = ref(pack, stage.toString())

/** Pack and stage or item of a [ref]. */
fun splitRef(ref: String): Pair<String, String> {
    val colon = ref.indexOf(':')
    return if (colon < 0) LANTERN_ROAD to ref else ref.substring(0, colon) to ref.substring(colon + 1)
}

fun LanternGame.pack(id: String): LanternPack? = packs.firstOrNull { it.id == id }

/** The game with this pack instead of its old row. */
fun LanternGame.withPack(pack: LanternPack): LanternGame =
    copy(packs = (packs.filter { it.id != pack.id } + pack).sortedBy { it.id })

/** The active story in effect: its pack is on and has a story; else null. */
fun LanternGame.activePack(): LanternPack? = pack(active.pack)?.takeIf { it.on && it.story != null }

/** Live damage of a Shade: hits of another run of the story only cover their taps. */
fun damage(game: LanternGame, pack: String, stage: Long): Long {
    val story = game.pack(pack)?.story ?: return 0
    val target = ref(pack, stage)
    val hits = game.strikes.sumOf { row -> row.hits.filter { it.target == target && it.run == story.run }.sumOf { it.strikes } }
    return hits + (story.shades.firstOrNull { it.stage == stage }?.carried ?: 0L)
}

/** Embers spent in all packs, on or off, forgotten and restarted stories too. */
fun spent(game: LanternGame): Long = game.packs.sumOf { p -> p.burnt + (p.story?.let { it.burnt + it.spent } ?: 0L) }

/** The greatest epoch of these games and their stories. */
internal fun epochs(vararg games: LanternGame): Long =
    games.maxOf { g -> maxOf(g.epoch, g.packs.maxOfOrNull { it.story?.epoch ?: 0L } ?: 0L) }

/** The story of [game]'s pack with its live damage inside the Shades. */
internal fun folded(game: LanternGame, pack: String, story: LanternStory): LanternStory =
    story.copy(shades = story.shades.map { it.copy(carried = damage(game, pack, it.stage)) })

private fun isStarted(pack: LanternPack): Boolean =
    pack.gen > 0 || pack.gear.isNotEmpty() || pack.story?.let { it.prologueWalked > 0 || it.open != null } == true

/** False: nothing was played or changed, so no backup and no file in Dropbox needs this game. */
fun started(game: LanternGame): Boolean = game.hero.isNotEmpty() ||
    game.packs.any { isStarted(it) || it.id != LANTERN_ROAD || !it.on || it.onAt != 0L }

/** One line of the import dialog. [stage] and [scenes] (all of the road) are 0 without the story's files. */
data class ProgressRow(val pack: String, val title: String, val stage: Long, val walked: Long, val scenes: Long)

/** The packs that are on and started, the active one first. [stages] = the road of a pack, null without its files. */
fun progressRows(game: LanternGame, stages: (pack: String) -> List<LanternStage>?): List<ProgressRow> {
    val active = game.activePack()?.id
    return game.packs.filter { it.on && isStarted(it) }.sortedWith(compareBy({ it.id != active }, { it.id })).map { p ->
        val walked = p.story?.walked ?: 0L
        val road = stages(p.id).orEmpty()
        var end = 0L
        val stage = road.firstOrNull { s ->
            end += s.scenes.size
            walked < end
        } ?: road.lastOrNull()
        ProgressRow(p.id, p.name.title, stage?.number ?: 0L, walked, road.sumOf { it.scenes.size.toLong() })
    }
}

// ------------------------------------------------------------ changes

/** After the old time, so that whoever saw the other change wins a merge. */
private fun later(now: Long, had: Long): Long = maxOf(now, had + 1)

/** Also for an update and for the files on a second device: then only the name can change. */
fun install(
    game: LanternGame,
    id: String,
    version: Long,
    title: String,
    author: String,
    content: Long,
    now: Long,
): LanternGame {
    val had = game.pack(id)
    val name = LanternName(version, title, author)
    val pack = when {
        had == null -> LanternPack(id, onAt = now, name = name)
        had.on -> had
        else -> had.copy(on = true, onAt = later(now, had.onAt))
    }
    val story = pack.story ?: LanternStory(game.epoch, pack.gen * RUNS_PER_GEN, content)
    val installed = game.withPack(pack.copy(name = maxOf(pack.name, name, BY_NAME), story = story))
    val active = if (installed.activePack() == null) LanternActive(id, later(now, game.active.at)) else game.active
    return stamped(game, installed.copy(active = active), now)
}

internal val BY_NAME: Comparator<LanternName> = compareBy({ it.version }, { it.title }, { it.author })

/** Hides the pack; everything stays for the next install. */
fun uninstall(game: LanternGame, id: String, now: Long): LanternGame {
    val pack = game.pack(id)?.takeIf { it.on } ?: return game
    return stamped(game, game.withPack(pack.copy(on = false, onAt = later(now, pack.onAt))), now)
}

/** [id] "" = no story. */
fun activate(game: LanternGame, id: String, now: Long): LanternGame {
    if (id.isNotEmpty() && game.pack(id)?.on != true) return game
    return stamped(game, game.copy(active = LanternActive(id, later(now, game.active.at))), now)
}

/**
 * Drops all of the pack but a small row. Its higher gen stops devices that still have the story.
 * The embers stay spent.
 */
fun forget(game: LanternGame, id: String, now: Long): LanternGame {
    val pack = game.pack(id) ?: return game
    val burnt = pack.burnt + (pack.story?.let { it.burnt + it.spent } ?: 0L)
    val hero = game.hero.map { row ->
        val worn = row.key in LanternGear.SLOTS && row.virtue.isNotEmpty() && splitRef(row.virtue).first == id
        if (worn) row.copy(virtue = "", at = later(now, row.at)) else row
    }
    val left = LanternPack(id, gen = pack.gen + 1, burnt = burnt, on = false, onAt = later(now, pack.onAt))
    return stamped(game, game.withPack(left).copy(hero = hero), now)
}

/** The story from its beginning; gear, finds and class stay, the embers stay spent. */
fun restartStory(game: LanternGame, id: String, now: Long): LanternGame {
    val pack = game.pack(id) ?: return game
    val old = pack.story ?: return game
    // The next run would belong to the next gen.
    if (old.run % RUNS_PER_GEN == RUNS_PER_GEN - 1) return game
    val story = LanternStory(old.epoch, old.run + 1, old.content, burnt = old.burnt + old.spent)
    return stamped(game, game.withPack(pack.copy(story = story)), now)
}

private fun stamped(before: LanternGame, after: LanternGame, now: Long): LanternGame =
    if (same(before, after)) before else after.copy(saved = now).sorted()

/**
 * The stories of [copy] replace the ones of [own]. [newId] is the gameId when there is no own game.
 * The caller notes "pending" when connected.
 */
fun replaceGame(own: LanternGame?, copy: LanternGame, now: Long, newId: String, deviceZone: ZoneId): LanternGame {
    val mine = own ?: copy
    val joined = merge(levelled(mine, copy), levelled(copy, mine), MergeMode.IMPORT)
    val epoch = epochs(mine, copy)
    val today = SagaEngine.dayOf(now, lanternZone(joined.zone, deviceZone))
    val yesterday = SagaEngine.dayStamp(SagaEngine.date(today).minusDays(1))
    val packs = joined.packs.map { replacedPack(it, mine, copy, yesterday, epoch, now) }
    return joined.copy(
        gameId = own?.gameId ?: newId,
        saved = now,
        heroClass = copy.heroClass,
        active = LanternActive(copy.active.pack, later(now, joined.active.at)),
        strikeFrom = now,
        // The taps of these two days may strike again.
        strikes = copy.strikes.map { if (it.day >= yesterday) it.copy(hits = emptyList()) else it.moved(copy, packs) },
        packs = packs,
    ).sorted()
}

/** [game] with every gen as high as in [other]: so gear, finds and name are united even if one side forgot the story. */
private fun levelled(game: LanternGame, other: LanternGame) =
    game.copy(packs = game.packs.map { it.copy(gen = maxOf(it.gen, other.pack(it.id)?.gen ?: 0L)) })

/** The strikes that stay go over into the new run of their story, so what was finished in it still counts. */
private fun LanternRow.moved(copy: LanternGame, packs: List<LanternPack>) = copy(
    hits = hits.map { hit ->
        val id = splitRef(hit.target).first
        val old = copy.pack(id)?.story
        val new = packs.firstOrNull { it.id == id }?.story
        if (old != null && new != null && hit.run == old.run) hit.copy(run = new.run) else hit
    },
)

/** The strikes of [copy] from the day [from] on are emptied, so only their damage goes into the Shades. */
private fun replacedPack(joined: LanternPack, own: LanternGame, copy: LanternGame, from: Int, epoch: Long, now: Long): LanternPack {
    val a = own.pack(joined.id)
    val b = copy.pack(joined.id)
    val fromCopy = b != null && (b.story != null || a?.story == null)
    val lost = if (fromCopy) copy.copy(strikes = copy.strikes.filter { it.day >= from }) else own
    val side = (if (fromCopy) b else a) ?: return joined
    // Above both gens, so the copy also stands against the side that forgot the pack.
    val differ = a != null && b != null && a.gen != b.gen
    val gen = joined.gen + if (differ) 1 else 0
    val run = if (differ) gen * RUNS_PER_GEN else maxOf(a?.story?.run ?: 0L, b?.story?.run ?: 0L) + 1
    return joined.copy(
        gen = gen,
        burnt = side.burnt,
        on = b?.on ?: side.on,
        onAt = if (b == null) side.onAt else later(now, maxOf(a?.onAt ?: 0L, b.onAt)),
        story = side.story?.let { folded(lost, joined.id, it).copy(run = run, epoch = epoch) },
    )
}

/** [own] so that it wins the next SYNC with [remote]: after a replace, a restore or a force push. */
fun raise(own: LanternGame, remote: LanternGame): LanternGame {
    val epoch = epochs(own, remote) + 1
    val packs = own.packs.map { p ->
        val gen = remote.pack(p.id)?.gen ?: 0L
        val raised = if (gen <= p.gen) p else p.copy(
            gen = gen + 1,
            story = p.story?.let { folded(own, p.id, it).copy(run = (gen + 1) * RUNS_PER_GEN) },
        )
        raised.copy(story = raised.story?.copy(epoch = epoch))
    }
    return own.copy(epoch = epoch, packs = packs)
}
