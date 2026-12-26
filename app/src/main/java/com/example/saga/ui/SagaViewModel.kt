package com.example.saga.ui

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.QuestaApplication
import com.example.data.local.entities.TagEntity
import com.example.data.sync.SafetyCopies
import com.example.saga.Collected
import com.example.saga.SagaBook
import com.example.saga.SagaPrefs
import com.example.saga.SagaRepository
import com.example.saga.SagaView
import com.example.saga.SagaWrites
import com.example.saga.SharedSaga
import com.example.ui.SAVE_FAILED_TOAST
import com.example.ui.settings.saveFile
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and actions of The Lantern Road. While the switch is off nothing is loaded, the game
 * database is not created and nothing is written. A failure in the game is logged, never thrown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SagaViewModel(
    private val app: QuestaApplication,
    /** The repository the sync uses too. */
    private val shared: SharedSaga = SharedSaga { SagaRepository.open(app, app.repository) },
    /** Called after each action of the player, so a sync can be asked for. */
    private val afterAction: () -> Unit = {},
) : ViewModel() {
    private val prefs = SagaPrefs.forApp(app)
    private val loaded = MutableStateFlow<SagaRepository?>(null)
    private val _isOpen = MutableStateFlow(false)
    private val _book = MutableStateFlow<SagaBook?>(null)

    val enabled: StateFlow<Boolean> = prefs.enabled

    /** Whether the Shade is shown above the tasks. */
    val strip: StateFlow<Boolean> = prefs.strip

    private val _paying = MutableStateFlow(false)

    /** A payment for gear runs. */
    val paying: StateFlow<Boolean> = _paying.asStateFlow()

    private val _chips = MutableSharedFlow<Collected>(extraBufferCapacity = 4)

    /** What a task just did in the game. */
    val chips: SharedFlow<Collected> = _chips.asSharedFlow()

    /** Typed but unsent lines, so Back never loses them. */
    val drafts = mutableMapOf<String, String>()
    val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    /** Null until the story files are read. */
    val book: StateFlow<SagaBook?> = _book.asStateFlow()

    val view: StateFlow<SagaView> = whenEnabled(SagaView()) { it.view }

    /** The little the task screen shows. */
    val stripView: StateFlow<SagaView> = whenEnabled(SagaView()) { it.strip }

    val emberCount: StateFlow<Int> = whenEnabled(0) { it.emberCount }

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

    fun open() {
        if (!enabled.value) return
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

    fun close() {
        _isOpen.value = false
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

    /** The Orb of Rebirth from the shop: also while the game is switched off. [say] gets what to tell the user. */
    fun rebirth(cls: String, say: (String) -> Unit) {
        viewModelScope.launch {
            var said = SAVE_FAILED_TOAST
            guard("the rebirth") {
                // Finished also when the app is closed in the middle, like every purchase.
                said = withContext(NonCancellable + Dispatchers.Default) { shared.get().rebirth(cls) }
                if (enabled.value) afterAction()
            }
            say(said)
        }
    }

    fun linkTag(tagId: String, virtueId: String?) = act("linking a tag") { it.linkTag(tagId, virtueId) }

    fun pickGear(stage: Long, itemId: String) = act("taking gear") { it.pickGear(stage, itemId) }

    /** [itemId] null = take off. */
    fun wearGear(slot: String, itemId: String?) = act("wearing gear") { it.wearGear(slot, itemId) }

    fun look(key: String, value: Int) = act("changing the look") { it.look(key, value) }

    fun buyGear(itemId: String, say: (String) -> Unit) = pay(say) { it.buyGear(itemId) }

    fun attuneGear(itemId: String, virtueId: String, say: (String) -> Unit) = pay(say) { it.attuneGear(itemId, virtueId) }

    fun temperGear(itemId: String, say: (String) -> Unit) = pay(say) { it.temperGear(itemId) }

    /** One payment at a time. [say] gets what to tell the user, if there is something. */
    private fun pay(say: (String) -> Unit, block: suspend (SagaRepository) -> String?) {
        if (!enabled.value || !_paying.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            var said: String? = SAVE_FAILED_TOAST
            try {
                guard("paying for gear") {
                    // Finished also when the app is closed in the middle, like every purchase.
                    said = withContext(NonCancellable + Dispatchers.Default) { block(repository()) }
                    afterAction()
                }
            } finally {
                _paying.value = false
            }
            said?.let(say)
        }
    }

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
        _book.value = it.book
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
                SagaViewModel(app, app.saga) { app.gamePlayed() }
            }
        }
    }
}
