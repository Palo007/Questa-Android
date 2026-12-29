package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.boot.BootGate
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.EventLogEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.SyncDataStore
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternLocal
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternParse
import com.example.saga.shared.canonValue
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.toJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/**
 * The story steps of story.json, which the web app plays too: each one is run through [SagaRepository]
 * and the stored game must be the expected one. The caller's stamps (story.at, story.dev, saved) are
 * taken from the vector only where the step's expected game leaves them as they were.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoryVectorTest {

    /** Cases this app has no step for. Every one is named here; nothing else is left out. */
    private val unmapped = mapOf(
        "word: empty gives the default" to "SagaRepository has no setWord step: words are only set inside choose",
    )

    private val book: SagaBook = SagaContent.load(
        File("src/main/assets/${SagaContent.DIR}").listFiles { f -> f.extension == "json" }!!
            .sortedBy { it.name }
            .map { it.readText() },
    )

    private var nowMs = 0L
    private lateinit var savedClock: () -> Long
    private lateinit var savedZone: () -> ZoneId

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        savedClock = BootGate.clock
        savedZone = BootGate.zoneProvider
        BootGate.clock = { nowMs }
        BootGate.zoneProvider = { ZoneId.of("UTC") }
    }

    @After
    fun tearDown() {
        BootGate.clock = savedClock
        BootGate.zoneProvider = savedZone
        AppBootQuiesce.quiesce()
    }

    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.text(key: String): String? = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.flag(key: String): Boolean = get(key)?.jsonPrimitive?.booleanOrNull == true
    private fun JsonObject.rows(key: String): List<JsonObject> = get(key)?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun game(e: JsonElement): LanternGame = (parseLantern(e) as LanternParse.Ok).game

    @Test
    fun storyCases() {
        val text = javaClass.getResourceAsStream("/lantern/story.json")!!.readBytes().toString(Charsets.UTF_8)
        val cases = Json.parseToJsonElement(text).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        val names = cases.map { it.str("name") }
        assertEquals("unmapped cases that are not in the file", emptySet<String>(), unmapped.keys - names.toSet())
        val failed = cases.filter { it.str("name") !in unmapped }.mapNotNull { case ->
            runCatching { play(case.obj("in"), case.obj("out")) }.exceptionOrNull()?.let { "${case.str("name")}: $it" }
        }
        assertEquals("story: ${failed.size} of ${cases.size} failed", "", failed.joinToString("\n"))
    }

    /** The cases were made with content 1 of the road; what content 2 adds is in story-saga.json. */
    private val bookOfContent1 = object : PackBooks {
        override val books = MutableStateFlow(mapOf(LANTERN_ROAD to PackBook(book, 1L)))
    }

    /** One case on its own databases. */
    private fun play(given: JsonObject, out: JsonObject) {
        val input = given["input"]?.jsonObject ?: JsonObject(emptyMap())
        nowMs = given.number("now")
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Default executors: withTransaction deadlocks on a same-thread transaction executor.
        val coreDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val sagaDb = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).allowMainThreadQueries().build()
        try {
            val core = RpgRepository(
                coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), coreDb.eventLogDao(),
                coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
                coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
                SyncDataStore(context), database = coreDb, hlc = DefaultHlcClock(1_000L) { }
            )
            val start = game(given.getValue("game"))
            val seed = input.text("seed")?.toLong() ?: 0L
            val saga = SagaRepository(
                sagaDb, core, bookOfContent1, { ZoneId.of("UTC") }, { seed }, deviceIdNow = { start.pack(LANTERN_ROAD)!!.story!!.dev },
            )
            val store = LanternStore(sagaDb)
            runBlocking {
                core.insertCharacter(CharacterEntity(lvl = 2, xp = 10, gold = 5.0, mp = 25, updatedAt = 0L))
                addTasks(core, input)
                addHistory(core, input)
                // The web steps measure the Shade again only with fitShade; here that means "never synced".
                val noted = input["comebackOpen"]?.takeIf { it !is JsonNull }?.jsonArray
                val local = LanternLocal(
                    known = if (input.flag("fitShade")) null else start.gameId,
                    comebackOpen = noted?.let { it[0].jsonPrimitive.content to it[1].jsonPrimitive.long },
                )
                store.write(Stored(), Stored(game = start, local = local))
                assertEquals("the given game does not survive the store", canon(toJson(start)), canon(toJson(store.read().game!!)))
                step(saga, given.str("step"), input)
                val want = toJson(game(out.getValue("game")))
                val got = stamps(toJson(store.read().game!!), toJson(start), want)
                assertEquals(canon(want), canon(got))
            }
        } finally {
            sagaDb.close()
            coreDb.close()
        }
    }

    private fun canon(e: JsonElement) = canonValue(e)

    private suspend fun step(saga: SagaRepository, name: String, input: JsonObject) {
        when (name) {
            "openNext" -> saga.openNext()
            "choose" -> saga.choose(
                choiceId = input.str("choiceId"),
                useSkill = input.flag("useSkill"),
                inputs = input["inputs"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
                useAlly = input.flag("useAlly"),
                shownAlly = input.text("shownAlly"),
            )
            "finish" -> saga.finishScene()
            "chooseClass" -> saga.chooseClass(input.str("classId"))
            "setVow" -> saga.vow(input.str("taskId"))
            "linkTask" -> saga.linkTask(input.str("taskId"), input.text("virtue"))
            "linkTag" -> saga.linkTag(input.str("tagId"), input.text("virtue"))
            "noteDeath" -> saga.noteDeathFlag(true)
            else -> error("no Android step for $name")
        }
    }

    private suspend fun addTasks(core: RpgRepository, input: JsonObject) {
        input.rows("tasks").forEachIndexed { i, t ->
            core.insertTask(
                TaskEntity(
                    id = t.str("id"), type = t.str("type"), title = t.str("title"), done = t.flag("done"),
                    streak = t.text("streak")?.toInt(), difficulty = t.text("difficulty") ?: "easy",
                    up = t.text("up")?.toBoolean(), createdAt = i + 1L, updatedAt = i + 1L,
                )
            )
        }
    }

    private suspend fun addHistory(core: RpgRepository, input: JsonObject) {
        for (e in input.rows("history")) {
            val marks = listOf("logOnly" to "log", "late" to "late").filter { e.flag(it.first) }
            core.insertImportedLog(
                EventLogEntity(
                    uid = e.text("uid"), timestamp = e.number("at"), kind = e.str("kind"), taskId = e.text("task"),
                    direction = e.text("dir")?.toInt(), taskType = e.text("type"), taskTitle = e.text("title"),
                    streak = e.text("streak")?.toInt(), value = e.text("value")?.toDouble(),
                    payloadJson = marks.takeIf { it.isNotEmpty() }
                        ?.let { list -> JsonObject(list.associate { it.second to JsonPrimitive(true) }).toString() },
                )
            )
        }
    }

    /** [got] with the caller's stamps of [want], for those the step's vector does not change from [start]. */
    private fun stamps(got: JsonObject, start: JsonObject, want: JsonObject): JsonObject {
        fun held(into: JsonObject, key: String, before: JsonObject, after: JsonObject): JsonObject =
            if (before[key] != after[key]) into else JsonObject(into + (key to after.getValue(key)))
        // The cases are games of version 1, so their one pack is The Lantern Road.
        fun story(of: JsonObject) = of.getValue("packs").jsonArray.single().jsonArray[1].jsonObject.obj("story")
        var story = story(got)
        for (key in listOf("at", "dev")) story = held(story, key, story(start), story(want))
        val row = got.getValue("packs").jsonArray.single().jsonArray
        val pack = JsonArray(listOf(row[0], JsonObject(row[1].jsonObject + ("story" to story))))
        return held(JsonObject(got + ("packs" to JsonArray(listOf(pack)))), "saved", start, want)
    }
}
