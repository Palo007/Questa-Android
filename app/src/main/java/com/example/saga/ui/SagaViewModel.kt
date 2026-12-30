package com.example.saga.ui

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.QuestaApplication
import com.example.data.local.entities.TagEntity
import com.example.data.sync.SafetyCopies
import com.example.saga.HeroLook
import com.example.saga.Collected
import com.example.saga.PackChoice
import com.example.saga.PackProblem
import com.example.saga.PackResult
import com.example.saga.PackStore
import com.example.saga.SagaPrefs
import com.example.saga.SagaRepository
import com.example.saga.SagaView
import com.example.saga.SagaWrites
import com.example.saga.Speak
import com.example.saga.SharedSaga
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackLang
import com.example.saga.shared.LANTERN_CONTENT
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.activePack
import com.example.saga.shared.pack
import com.example.text.tr
import com.example.ui.SAVE_FAILED_TOAST
import com.example.ui.settings.deleteFailedSave
import com.example.ui.settings.saveFile
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and actions of the stories. While the switch is off nothing is loaded, the game
 * database is not created and nothing is written. A failure in the game is logged, never thrown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SagaViewModel(
    private val app: QuestaApplication,
    /** The repository the sync uses too. */
    private val shared: SharedSaga = app.saga,
    /** The files of the story packages; the ones [shared] reads. */
    private val packs: PackStore = app.packStore,
    /** Called after each action of the player, so a sync can be asked for. */
    private val afterAction: () -> Unit = {},
) : ViewModel() {
    private val prefs = SagaPrefs.forApp(app)
    private val loaded = MutableStateFlow<SagaRepository?>(null)
    private val _isOpen = MutableStateFlow(false)

    /** Another one after Android had put the app away, the same after a turn of the phone. */
    val opening: String = UUID.randomUUID().toString()

    val enabled: StateFlow<Boolean> = prefs.enabled

    /** Whether the Shade is shown above the tasks. */
    val strip: StateFlow<Boolean> = prefs.strip

    /** The language the player reads stories in, with the device's languages. */
    val language: StateFlow<Speak> = prefs.language

    private val _paying = MutableStateFlow(false)

    /** A payment for gear runs. */
    val paying: StateFlow<Boolean> = _paying.asStateFlow()

    private val _chips = MutableSharedFlow<Collected>(extraBufferCapacity = 4)

    /** What a task just did in the game. */
    val chips: SharedFlow<Collected> = _chips.asSharedFlow()

    /** Typed but unsent lines, so Back never loses them. */
    val drafts = mutableMapOf<String, String>()
    val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    val view: StateFlow<SagaView> = whenEnabled(SagaView()) { it.view }

    /** The little the task screen shows. */
    val stripView: StateFlow<SagaView> = whenEnabled(SagaView()) { it.strip }

    /** The hero for the header; null while the game is off, not read yet or not started. */
    val hero: StateFlow<HeroLook?> = whenEnabled(null) { it.hero }

    val emberCount: StateFlow<Int> = whenEnabled(0) { it.emberCount }

    /** For the stories page. */
    val stories: StateFlow<List<StoryRow>> = whenEnabled(emptyList()) {
        combine(games().watch(), packs.books, prefs.language) { stored, books, speak ->
            storyRows(stored.game, books, speak, packs::info)
        }
            .flowOn(Dispatchers.IO)
    }

    private val _packWork = MutableStateFlow(PackWork())

    /** The step of the stories page that runs, or what it waits for. */
    val packWork: StateFlow<PackWork> = _packWork.asStateFlow()

    /** The user's tags, for linking them to virtues. */
    val tags: StateFlow<List<TagEntity>> = app.repository.allTags
        .catch { Log.w(TAG, "tags failed", it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), emptyList())

    /** The last game that was replaced, or null. */
    val lastCopy: StateFlow<SafetyCopies.Copy?> = flow { emitAll(app.gameCopies.latest) }
        .flowOn(Dispatchers.IO)
        .catch { Log.w(TAG, "reading the safety copies failed", it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    /** The raw text of the last game that could not be read and was replaced, or null. Only to save. */
    val damagedCopy: StateFlow<SafetyCopies.Copy?> = flow { emitAll(app.gameCopies.damaged) }
        .flowOn(Dispatchers.IO)
        .catch { Log.w(TAG, "reading the safety copies failed", it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    suspend fun damagedText(): String = withContext(Dispatchers.IO) {
        app.gameCopies.damaged.value?.file?.readText() ?: throw java.io.IOException("There is no damaged game any more")
    }

    init {
        // Lines typed for the old game must not turn up in the new one.
        viewModelScope.launch { SagaWrites.replaced.drop(1).collect { drafts.clear() } }
        viewModelScope.launch {
            enabled.collectLatest { on ->
                if (!on) {
                    _isOpen.value = false
                    return@collectLatest
                }
                guard("watching the log") {
                    val repo = repository()
                    // New log rows may earn embers. The mark is one small row, not the whole log.
                    app.repository.logMark.collect {
                        guard("counting embers") { announce(withContext(Dispatchers.Default) { repo.collectEmbers() }) }
                        delay(SETTLE_MS)
                    }
                }
            }
        }
    }

    /** The page the game shows when it is opened; set before [isOpen]. */
    internal var startPage = SagaPage.ROAD
        private set

    fun open() = open(SagaPage.ROAD)

    /** The avatar in the header: the hero's gear. */
    fun openGear() = open(SagaPage.GEAR)

    private fun open(page: SagaPage) {
        if (!enabled.value) return
        startPage = page
        _isOpen.value = true
        act("counting embers", byPlayer = false) {
            it.collectEmbers()
            it.lookAgain()
        }
    }

    /** Only for what was done just now: events that arrive late from another device stay silent. */
    private fun announce(c: Collected) {
        if (c.newestAt > 0 && app.repository.physicalNow() - c.newestAt < JUST_NOW_MS) _chips.tryEmit(c)
    }

    fun setStrip(on: Boolean) = prefs.setStrip(on)

    /** "" = as this device. Kept on the device only. */
    fun setStoryLanguage(code: String) = prefs.setStoryLanguage(code)

    private fun roadTitle(): String {
        val road = packs.books.value[LANTERN_ROAD] ?: return ROAD_TITLE
        val lang = prefs.shownLanguage(road.languages)
        return if (lang == PackLang.EN) ROAD_TITLE else road.shown(lang).title.ifEmpty { ROAD_TITLE }
    }

    fun close() {
        _isOpen.value = false
        dropPackage()
    }

    fun setEnabled(on: Boolean) {
        prefs.setEnabled(on)
        if (!on) close()
    }

    /** Call whenever the character changes, so a fall to 0 HP is noticed. */
    fun onCharacter(needsDeathAcknowledge: Boolean) =
        act("noting the hero", byPlayer = false) { it.noteDeathFlag(needsDeathAcknowledge) }

    fun openNext() = act("opening a scene") { it.openNext() }

    fun choose(choiceId: String, useSkill: Boolean, inputs: Map<String, String>) =
        act("choosing") { it.choose(choiceId, useSkill, inputs) }

    fun chooseWithAlly(choiceId: String, useSkill: Boolean, inputs: Map<String, String>) {
        val shown = view.value.scene?.ally
        act("choosing") { it.choose(choiceId, useSkill, inputs, useAlly = true, shownAlly = shown) }
    }

    fun linkTask(taskId: String, virtueId: String?) = act("linking a task") { it.linkTask(taskId, virtueId) }

    fun vow(taskId: String) = act("choosing a task") { it.vow(taskId) }

    fun finishScene() = act("finishing a scene") { it.finishScene() }

    fun chooseClass(classId: String) = act("choosing a class") { it.chooseClass(classId) }

    /** The Orb of Rebirth from the shop: also while the game is switched off. [tell] gets what to tell the user. */
    fun rebirth(cls: String, tell: (String) -> Unit) {
        viewModelScope.launch {
            var said = tr(SAVE_FAILED_TOAST)
            guard("the rebirth") {
                // Finished also when the app is closed in the middle, like every purchase.
                said = withContext(NonCancellable + Dispatchers.Default) { shared.get().rebirth(cls) }
                if (enabled.value) afterAction()
            }
            tell(said)
        }
    }

    fun linkTag(tagId: String, virtueId: String?) = act("linking a tag") { it.linkTag(tagId, virtueId) }

    fun pickGear(pack: String, stage: Long, itemId: String) = act("taking gear") { it.pickGear(pack, stage, itemId) }

    /** [ref] null = take off. */
    fun wearGear(slot: String, ref: String?) = act("wearing gear") { it.wearGear(slot, ref) }

    fun look(key: String, value: Int) = act("changing the look") { it.look(key, value) }

    fun buyGear(pack: String, itemId: String, tell: (String) -> Unit) = pay(tell) { it.buyGear(pack, itemId) }

    fun attuneGear(ref: String, virtueId: String, tell: (String) -> Unit) = pay(tell) { it.attuneGear(ref, virtueId) }

    fun temperGear(ref: String, tell: (String) -> Unit) = pay(tell) { it.temperGear(ref) }

    /** One payment at a time. [tell] gets what to tell the user, if there is something. */
    private fun pay(tell: (String) -> Unit, block: suspend (SagaRepository) -> SagaRepository.Paid?) {
        if (!enabled.value || !_paying.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            var paid: SagaRepository.Paid? = null
            var failed = true
            try {
                guard("paying for gear") {
                    // Finished also when the app is closed in the middle, like every purchase.
                    paid = withContext(NonCancellable + Dispatchers.Default) { block(repository()) }
                    failed = false
                    afterAction()
                }
            } finally {
                _paying.value = false
            }
            if (failed) tell(wording()(SAVE_FAILED_TOAST)) else paid?.let { tell(worded(it)) }
        }
    }

    /** In the language of the story screens at this moment. */
    private fun wording() = ScreenText.load(app.assets, prefs.language.value)

    private fun worded(paid: SagaRepository.Paid): String {
        val say = wording()
        return when (paid) {
            is SagaRepository.Paid.Bought -> say("Bought: {item}", "item" to paid.item)
            is SagaRepository.Paid.Tempered -> say("Tempered: {item}", "item" to paid.item)
            is SagaRepository.Paid.Attuned ->
                say("Now for {virtue}: {item}", "virtue" to say(virtueLabel(paid.virtue)), "item" to paid.item)
            SagaRepository.Paid.NoGold -> say("Not enough gold")
        }
    }

    /** Into the story. [then] is called when it is the active one, with true when something of it is on the table. */
    fun playStory(id: String, tell: (String) -> Unit, then: (Boolean) -> Unit = {}) {
        var onTable = false
        storyStep(StoryStep.PLAY, id, tell, { then(onTable) }) {
            // What was done so far still strikes for the old story.
            it.collectEmbers()
            val active = games().read().game?.activePack()?.id == id || it.activatePack(id)
            if (active) guard("opening the story") { onTable = it.openFree() }
            active
        }
    }

    fun restartStory(id: String, tell: (String) -> Unit) = storyStep(StoryStep.RESTART, id, tell) { it.restartStory(id) }

    fun uninstallStory(id: String, tell: (String) -> Unit) = storyStep(StoryStep.UNINSTALL, id, tell) { packs.uninstall(id) }

    fun forgetStory(id: String, tell: (String) -> Unit) = storyStep(StoryStep.FORGET, id, tell) {
        packs.forget(id) { old -> app.keepGameCopy(old, damaged = false) }
    }

    /** The Lantern Road comes with the app, so it needs no file. */
    fun installRoad(step: StoryStep, tell: (String) -> Unit) = storyStep(step, LANTERN_ROAD, tell) {
        it.installPack(LANTERN_ROAD, version = 1, ROAD_TITLE, author = "", LANTERN_CONTENT)
    }

    /** One step at a time. [tell] gets what to tell the user, if there is something. */
    private fun storyStep(
        step: StoryStep,
        id: String,
        tell: (String) -> Unit,
        then: () -> Unit = {},
        work: suspend (SagaRepository) -> Boolean,
    ) {
        if (!startWork(PackWork(busy = true))) return
        viewModelScope.launch {
            var ok = false
            try {
                guard("the story step $step") {
                    ok = withContext(NonCancellable + Dispatchers.Default) {
                        val repo = repository()
                        // A sync may have changed the story while the page or a question was open.
                        val now = storyRows(games().read().game, packs.books.value, prefs.language.value, packs::info).firstOrNull { it.id == id }
                        now != null && step in now.steps && work(repo)
                    }
                    if (ok) afterAction()
                }
            } finally {
                _packWork.value = PackWork()
            }
            val say = wording()
            if (!ok) {
                tell(say(STEP_FAILED))
            } else if (step.installs) {
                val title = roadTitle().let { if (it == ROAD_TITLE) say(it) else it }
                tell(say("Installed: {title}", "title" to title))
            }
            if (ok) then()
        }
    }

    /** Checks the chosen file; then the page asks, or says what is wrong. */
    fun checkPackage(uri: Uri) {
        if (!startWork(PackWork(busy = true, checking = true))) return
        open() // closed when Android restarted the app behind the file choice
        viewModelScope.launch {
            var found: PackResult = PackProblem.NoGame
            try {
                guard("checking a story") { found = packs.check(uri) }
            } finally {
                val wanted = _packWork.value.checking
                val got = found
                _packWork.value = when {
                    !wanted -> PackWork()
                    got is PackChoice -> PackWork(question = PackQuestion(got))
                    else -> PackWork(problem = got as? PackProblem)
                }
            }
        }
    }

    /** Yes to the package in question. */
    fun installPackage(tell: (String) -> Unit) {
        val asked = _packWork.value.question ?: return
        if (!startWork(PackWork(busy = true, question = asked))) return
        viewModelScope.launch {
            var after = PackWork(problem = PackProblem.NoGame)
            var done = false
            try {
                guard("installing a story") {
                    val label = asked.choice.manifest
                    // A sync may have brought the story of another author since the check.
                    val known = withContext(Dispatchers.IO) { games().read().game?.pack(label.id)?.name?.author.orEmpty() }
                    val other = known.takeIf { it.isNotEmpty() && it != label.author }
                    if (other != null && other != asked.otherAuthor) {
                        after = PackWork(question = PackQuestion(asked.choice, other))
                        return@guard
                    }
                    val problem = packs.install(asked.choice)
                    after = PackWork(problem = problem)
                    done = problem == null
                    if (done) afterAction()
                }
            } finally {
                _packWork.value = after
            }
            if (done) {
                val title = asked.choice.title(prefs.shownLanguage(asked.choice.languages))
                tell(wording()("Installed: {title}", "title" to title))
            }
        }
    }

    /** Saves an installed story as a file. The answer is a system message: the page may be closed by now. */
    fun exportStory(id: String, uri: Uri) {
        val free = startWork(PackWork(busy = true))
        viewModelScope.launch {
            withContext(NonCancellable) {
                var begun = false
                var problem: PackProblem? = PackProblem.NoStorage
                try {
                    if (free) {
                        problem = packs.export(id) { app.contentResolver.openOutputStream(uri, "wt").also { begun = it != null } }
                    }
                    if (problem != null) withContext(Dispatchers.IO) { deleteFailedSave(app, uri, begun) }
                } finally {
                    if (free) _packWork.value = PackWork()
                }
                val say = wording()
                val text = when {
                    problem == null -> {
                        val title = packs.info(id)?.let { it.title(prefs.shownLanguage(it.languages)) } ?: id
                        say("Exported: {title}", "title" to title)
                    }
                    (problem as? PackProblem.Refused)?.code == PackCode.E_HASH -> say(EXPORT_DAMAGED)
                    else -> say(STEP_FAILED)
                }
                Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Drops the question or the message. What runs goes on, but a check then asks nothing. */
    fun dropPackage() = _packWork.update { PackWork(busy = it.busy) }

    /** False = something else runs. */
    private fun startWork(work: PackWork): Boolean {
        val old = _packWork.value
        return enabled.value && !old.busy && _packWork.compareAndSet(old, work)
    }

    private fun games() = LanternStore(LanternDatabase.getDatabase(app))

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            saveFile(app, uri, "Game saved") {
                check(enabled.value) { "The game is switched off" }
                repository().exportSave()
            }
        }
    }

    fun importFrom(uri: Uri, onDone: (Boolean) -> Unit) = replaceGame(onDone) {
        val input = app.contentResolver.openInputStream(uri) ?: error("no input stream")
        input.use { it.bufferedReader().readText() }
    }

    /** Goes back to the game in [copy]. The one it replaces becomes the newest copy. */
    fun goBackTo(copy: SafetyCopies.Copy, onDone: (Boolean) -> Unit) = replaceGame(onDone) { copy.file.readText() }

    private fun replaceGame(onDone: (Boolean) -> Unit, read: () -> String) {
        viewModelScope.launch {
            var ok = false
            if (enabled.value) guard("loading a game") {
                val text = withContext(Dispatchers.IO) { read() }
                ok = withContext(Dispatchers.Default) {
                    repository().importSave(
                        text,
                        keep = { old -> app.gameCopies.save(ofDropbox = false, old) },
                        keepDamaged = { old -> app.gameCopies.saveDamaged(old) },
                    )
                }
            }
            // On its own: the game is loaded, also when this fails.
            if (ok) guard("counting the finished tasks") { withContext(Dispatchers.Default) { repository().collectEmbers() } }
            if (ok) guard("asking for a sync") { afterAction() }
            onDone(ok)
        }
    }

    private suspend fun repository(): SagaRepository = shared.get().also {
        loaded.value = it
    }

    private fun <T> whenEnabled(off: T, read: (SagaRepository) -> Flow<T>): StateFlow<T> =
        prefs.enabled
            .flatMapLatest { on -> if (on) loaded.filterNotNull().flatMapLatest(read) else flowOf(off) }
            .catch { Log.w(TAG, "reading the game failed", it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), off)

    private fun act(what: String, byPlayer: Boolean = true, block: suspend (SagaRepository) -> Unit) {
        if (!enabled.value) return
        viewModelScope.launch {
            guard(what) {
                withContext(Dispatchers.Default) { block(repository()) }
                if (byPlayer) afterAction()
            }
        }
    }

    private suspend fun guard(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "$what failed", e)
        }
    }

    companion object {
        private const val TAG = "LanternRoad"
        private const val SETTLE_MS = 500L
        private const val JUST_NOW_MS = 30_000L
        private const val STOP_MS = 5_000L

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as QuestaApplication
                SagaViewModel(app, app.saga, app.packStore) { app.gamePlayed() }
            }
        }
    }
}
