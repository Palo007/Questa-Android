package com.example.saga.data

import android.content.Context
import android.database.Cursor
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.clock.PhysicalClock
import com.example.saga.SagaEngine
import com.example.saga.shared.LanternGameV1
import com.example.saga.shared.LanternLegacy
import java.time.ZoneId
import java.util.UUID

/** The Lantern Road's own database. The app's sync and backups don't read its tables. */
@Database(
    entities = [
        GameHeadEntity::class,
        GameDayEntity::class,
        GameDayTaskEntity::class,
        GameStrikeEntity::class,
        GameLocalEntity::class,
        StrikeNoteEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class LanternDatabase : RoomDatabase() {
    abstract fun dao(): LanternDao

    companion object {
        /** Adds Shades, strikes and finds; a game already begun keeps everything it had. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `strikeDay` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `allyUsedStage` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `taskLinksJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `saga_choice` ADD COLUMN `allyTitle` TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `strike` (`eventKey` TEXT NOT NULL, `localDay` INTEGER NOT NULL, " +
                        "`taskId` TEXT NOT NULL, `title` TEXT NOT NULL, `strikes` INTEGER NOT NULL, `at` INTEGER NOT NULL, " +
                        "`todo` INTEGER NOT NULL, `notes` TEXT NOT NULL, `stage` INTEGER NOT NULL, PRIMARY KEY(`eventKey`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shade` (`stage` INTEGER NOT NULL, `health` INTEGER NOT NULL, " +
                        "`carried` INTEGER NOT NULL, `vowTaskId` TEXT, `vowTitle` TEXT, `fellBy` TEXT, PRIMARY KEY(`stage`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `road_find` (`localDay` INTEGER NOT NULL, `findId` TEXT NOT NULL, " +
                        "PRIMARY KEY(`localDay`))",
                )
            }
        }

        /**
         * The game becomes version 2: a strike row holds its hits, the finds stand in the head.
         * Room runs this in a transaction: when it throws, the old game stays.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val head = db.rows("SELECT text FROM game_head WHERE id = 1") { text("text") }.firstOrNull()
                val new = head?.let { upgrade(it, rowsV1(db)) }
                db.execSQL("DROP TABLE `game_strike`")
                db.execSQL("DROP TABLE `game_find`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `game_strike` (`day` INTEGER NOT NULL, `task` TEXT NOT NULL, " +
                        "`hits` TEXT NOT NULL, PRIMARY KEY(`day`, `task`))",
                )
                // Set by an app that could read less than this one.
                db.execSQL("UPDATE game_local SET newer = 0")
                if (new == null) return
                db.execSQL("UPDATE game_head SET text = ? WHERE id = 1", arrayOf<Any>(new.head))
                for (r in new.strikes) db.add("game_strike (day, task, hits)", r.day, r.task, r.hits)
            }

            private fun rowsV1(db: SupportSQLiteDatabase) = RowsV1(
                days = db.rows("SELECT * FROM game_day ORDER BY day") { GameDayEntity(int("day"), int("back") != 0) },
                tasks = db.rows("SELECT * FROM game_day_task ORDER BY day, task") {
                    GameDayTaskEntity(int("day"), text("task"), text("virtue"))
                },
                strikes = db.rows("SELECT * FROM game_strike ORDER BY day, task, stage") {
                    listOf(int("day"), text("task"), long("stage"), long("strikes"), long("taps"))
                },
                finds = db.rows("SELECT * FROM game_find ORDER BY day") { listOf(int("day"), text("find")) },
            )
        }

        @Volatile private var instance: LanternDatabase? = null

        fun getDatabase(context: Context): LanternDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                LanternDatabase::class.java,
                "lantern_road.db",
            ).addMigrations(
                MIGRATION_1_2,
                Migration2To3(
                    now = { PhysicalClock.nowMs() }, // clock-ok:tap-physical
                    zone = { ZoneId.systemDefault().id },
                    newId = { UUID.randomUUID().toString() },
                    dev = { "" },
                ),
                MIGRATION_3_4,
            ).openHelperFactory(DamagedFileFactory(context.applicationContext)).build().also { instance = it }
        }
    }
}

/**
 * Events counted before the update never strike again, also after travel: strikes start after the latest old one,
 * and the rows of its day and the day before (in any zone) cover no tap. The full lantern (task "") keeps its taps.
 */
internal fun afterUpdate(game: LanternGameV1, lastStrikeAt: Long?, now: Long): LanternGameV1 {
    if (lastStrikeAt == null) return game.copy(strikeFrom = minOf(game.strikeFrom, now))
    // Never later than now: a clock that was ahead must not stop all strikes.
    val from = minOf(lastStrikeAt + 1, now)
    val day = SagaEngine.date(SagaEngine.dayOf(from, ZoneId.of(game.zone)))
    val since = SagaEngine.dayStamp(day.minusDays(1))
    return game.copy(
        strikeFrom = from,
        strikes = game.strikes.map { if (it.day >= since && it.task != "") it.copy(taps = 0) else it },
    )
}

/**
 * The game of the old tables becomes the shared game (version 1), converted like an old save file.
 * Room runs this in a transaction: when it throws, the old game stays.
 */
class Migration2To3(
    private val now: () -> Long,
    private val zone: () -> String,
    private val newId: () -> String,
    private val dev: () -> String,
) : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        createTables(db)
        val state = db.rows("SELECT * FROM saga_state WHERE id = 1") { state() }.firstOrNull()
        if (state != null) {
            val at = now()
            val zoneId = zone()
            val rows = oldRows(db, state)
            val game = LanternLegacy.toGameV1(rows, zoneId, at, dev(), newId())
            insertGame(db, afterUpdate(game, rows.strikes.maxOfOrNull { it.at }, at))
            insertLocal(db)
            insertNotes(db, SagaEngine.dayOf(at, ZoneId.of(zoneId)))
        }
        for (table in OLD_TABLES) db.execSQL("DROP TABLE `$table`")
    }

    private fun createTables(db: SupportSQLiteDatabase) {
        fun table(name: String, columns: String) = db.execSQL("CREATE TABLE IF NOT EXISTS `$name` ($columns)")
        table("game_head", "`id` INTEGER NOT NULL, `text` TEXT NOT NULL, PRIMARY KEY(`id`)")
        table("game_day", "`day` INTEGER NOT NULL, `back` INTEGER NOT NULL, PRIMARY KEY(`day`)")
        table(
            "game_day_task",
            "`day` INTEGER NOT NULL, `task` TEXT NOT NULL, `virtue` TEXT NOT NULL, PRIMARY KEY(`day`, `task`)",
        )
        table(
            "game_strike",
            "`day` INTEGER NOT NULL, `task` TEXT NOT NULL, `stage` INTEGER NOT NULL, `strikes` INTEGER NOT NULL, " +
                "`taps` INTEGER NOT NULL, PRIMARY KEY(`day`, `task`, `stage`)",
        )
        table("game_find", "`day` INTEGER NOT NULL, `find` TEXT NOT NULL, PRIMARY KEY(`day`)")
        table(
            "game_local",
            "`id` INTEGER NOT NULL, `known` TEXT, `pending` TEXT, `linkNo` INTEGER NOT NULL, `playSeq` INTEGER NOT NULL, " +
                "`sentSeq` INTEGER NOT NULL, `continued` INTEGER NOT NULL, `newer` INTEGER NOT NULL, `lastError` TEXT, " +
                "`badRev` TEXT, `deathNoted` INTEGER NOT NULL, `comebackSeed` TEXT, `comebackAt` INTEGER NOT NULL, " +
                "`pausedFrom` INTEGER NOT NULL, `pausedTo` INTEGER NOT NULL, PRIMARY KEY(`id`)",
        )
        table(
            "strike_note",
            "`day` INTEGER NOT NULL, `task` TEXT NOT NULL, `title` TEXT NOT NULL, `names` TEXT NOT NULL, " +
                "PRIMARY KEY(`day`, `task`)",
        )
    }

    private fun Cursor.state() = LanternLegacy.State(
        startDay = int("startDay"),
        embersSpent = int("embersSpent"),
        classId = textOrNull("classId"),
        prologueWalked = int("prologueWalked"),
        walked = int("walked"),
        openSceneId = textOrNull("openSceneId"),
        openKind = textOrNull("openKind"),
        openSeed = long("openSeed"),
        openResultId = if (isNull(column("openResultId"))) null else long("openResultId"),
        comebackPending = int("comebackPending") != 0,
        welcomePending = int("welcomePending") != 0,
        skillUsedStage = int("skillUsedStage"),
        wordsJson = text("wordsJson"),
        tagLinksJson = text("tagLinksJson"),
        strikeDay = int("strikeDay"),
        allyUsedStage = int("allyUsedStage"),
        taskLinksJson = text("taskLinksJson"),
    )

    private fun oldRows(db: SupportSQLiteDatabase, state: LanternLegacy.State) = LanternLegacy.Rows(
        state = state,
        credits = db.rows("SELECT * FROM ember_credit ORDER BY localDay, taskId") {
            LanternLegacy.Credit(int("localDay"), text("taskId"), int("embers"), textOrNull("virtue"))
        },
        choices = db.rows("SELECT * FROM saga_choice ORDER BY seq") {
            LanternLegacy.Choice(
                sceneId = text("sceneId"),
                choiceId = text("choiceId"),
                at = long("at"),
                seq = long("seq"),
                tier = textOrNull("tier"),
                die1 = int("die1"),
                die2 = int("die2"),
                bonus = int("bonus"),
                target = int("target"),
                skillUsed = int("skillUsed") != 0,
                allyTitle = textOrNull("allyTitle"),
            )
        },
        memories = db.rows("SELECT * FROM saga_memory ORDER BY seq") { LanternLegacy.Memory(text("memoryId"), long("seq")) },
        items = db.rows("SELECT * FROM saga_item ORDER BY seq") { LanternLegacy.Item(text("itemId"), long("seq")) },
        strikes = db.rows("SELECT * FROM strike ORDER BY at, eventKey") {
            LanternLegacy.StrikeRecord(int("localDay"), text("taskId"), int("strikes"), long("at"), int("stage"))
        },
        shades = db.rows("SELECT * FROM shade ORDER BY stage") {
            LanternLegacy.Shade(
                int("stage"), int("health"), int("carried"), textOrNull("vowTaskId"), textOrNull("vowTitle"), textOrNull("fellBy"),
            )
        },
        finds = db.rows("SELECT * FROM road_find ORDER BY localDay") { LanternLegacy.Find(int("localDay"), text("findId")) },
    )

    private fun insertGame(db: SupportSQLiteDatabase, game: LanternGameV1) {
        db.add("game_head (id, text)", 1, headTextV1(game))
        for (d in game.days) {
            db.add("game_day (day, back)", d.day, if (d.back) 1 else 0)
            for ((task, virtue) in d.tasks) db.add("game_day_task (day, task, virtue)", d.day, task, virtue)
        }
        for (r in game.strikes) db.add("game_strike (day, task, stage, strikes, taps)", r.day, r.task, r.stage, r.strikes, r.taps)
        for ((day, find) in game.finds) db.add("game_find (day, find)", day, find)
    }

    /** What the old state row knows of this device. */
    private fun insertLocal(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO game_local (id, linkNo, playSeq, sentSeq, continued, newer, deathNoted, comebackAt, pausedFrom, pausedTo) " +
                "SELECT 1, 0, 0, 0, 0, 0, deathNoted, 0, pausedFrom, pausedTo FROM saga_state WHERE id = 1",
        )
    }

    /** Today's strikes per task: the latest title and every bonus. */
    private fun insertNotes(db: SupportSQLiteDatabase, today: Int) {
        val struck = db.rows("SELECT * FROM strike WHERE localDay = $today ORDER BY at, eventKey") {
            StrikeNote(today, text("taskId"), text("title"), text("notes").split(',').filter { it.isNotEmpty() })
        }
        for ((task, notes) in struck.groupBy { it.task }) {
            val row = StrikeNote(today, task, notes.last().title, notes.flatMap { it.names }.distinct()).toEntity()
            db.add("strike_note (day, task, title, names)", row.day, row.task, row.title, row.names)
        }
    }

    private companion object {
        val OLD_TABLES = listOf("saga_state", "ember_credit", "saga_choice", "saga_memory", "saga_item", "strike", "shade", "road_find")
    }
}

// ------------------------------------------------------------ plain SQL for the migrations

private fun SupportSQLiteDatabase.add(into: String, vararg values: Any) =
    execSQL("INSERT INTO $into VALUES (${values.joinToString { "?" }})", values)

private fun <T> SupportSQLiteDatabase.rows(sql: String, one: Cursor.() -> T): List<T> = query(sql).use { c ->
    buildList { while (c.moveToNext()) add(c.one()) }
}

private fun Cursor.column(name: String) = getColumnIndexOrThrow(name)

private fun Cursor.int(name: String) = getInt(column(name))

private fun Cursor.long(name: String) = getLong(column(name))

private fun Cursor.text(name: String) = getString(column(name))

private fun Cursor.textOrNull(name: String): String? = column(name).let { if (isNull(it)) null else getString(it) }
