package com.example.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.datastore.preferences.core.Preferences
import com.example.data.sync.SyncKeys
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.first

data class ScrollPosition(val index: Int = 0, val offset: Int = 0)

/** The lists whose position is kept, with their two keys in the settings file. */
enum class ScrollTab(val index: Preferences.Key<Int>, val offset: Preferences.Key<Int>) {
    HABITS(SyncKeys.UI_SCROLL_HABITS_INDEX, SyncKeys.UI_SCROLL_HABITS_OFFSET),
    DAILIES(SyncKeys.UI_SCROLL_DAILIES_INDEX, SyncKeys.UI_SCROLL_DAILIES_OFFSET),
    TODOS(SyncKeys.UI_SCROLL_TODOS_INDEX, SyncKeys.UI_SCROLL_TODOS_OFFSET),
    REWARDS(SyncKeys.UI_SCROLL_REWARDS_INDEX, SyncKeys.UI_SCROLL_REWARDS_OFFSET),
}

data class UiStatePrefs(
    val searchQuery: String = "",
    val selectedTag: String? = null,
    val dailyFilter: String = "all",
    val habitFilter: String = "all",
    val todoFilter: String = "active",
    val habitSort: String = "manual",
    val dailySort: String = "manual",
    val todoSort: String = "manual",
    val rewardSort: String = "manual",
    val selectedTab: Int = 0,
    val scroll: Map<ScrollTab, ScrollPosition> = emptyMap(),
) {
    companion object {
        fun from(p: Preferences): UiStatePrefs = UiStatePrefs(
            searchQuery = p[SyncKeys.UI_SEARCH_QUERY] ?: "",
            selectedTag = p[SyncKeys.UI_SELECTED_TAG],
            dailyFilter = p[SyncKeys.UI_DAILY_FILTER] ?: "all",
            habitFilter = p[SyncKeys.UI_HABIT_FILTER] ?: "all",
            todoFilter = p[SyncKeys.UI_TODO_FILTER] ?: "active",
            habitSort = p[SyncKeys.UI_HABIT_SORT] ?: "manual",
            dailySort = p[SyncKeys.UI_DAILY_SORT] ?: "manual",
            todoSort = p[SyncKeys.UI_TODO_SORT] ?: "manual",
            rewardSort = p[SyncKeys.UI_REWARD_SORT] ?: "manual",
            selectedTab = p[SyncKeys.UI_SELECTED_TAB] ?: 0,
            scroll = ScrollTab.entries.associateWith { ScrollPosition(p[it.index] ?: 0, p[it.offset] ?: 0) },
        )
    }
}

/** Key of a list's "nothing here yet" row: while it shows, the real rows may still be on their way. */
internal const val EMPTY_ROW = "empty"

/**
 * Puts [listState] back to the [saved] position once, then reports every later position to
 * [onScrolled]. It never moves a list that the user has moved already.
 */
@Composable
internal fun KeepScroll(listState: LazyListState, saved: suspend () -> ScrollPosition, onScrolled: (ScrollPosition) -> Unit) {
    val savedNow by rememberUpdatedState(saved)
    val report by rememberUpdatedState(onScrolled)
    LaunchedEffect(listState) {
        val top = ScrollPosition()
        fun position() = ScrollPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        val at = savedNow()
        if (at != top) {
            // After a restart the rows come later than the list.
            fun rowsAreThere() = listState.layoutInfo.let { l -> l.totalItemsCount > at.index && l.visibleItemsInfo.none { it.key == EMPTY_ROW } }
            snapshotFlow { rowsAreThere() || listState.isScrollInProgress || position() != top }.first { it }
            if (!listState.isScrollInProgress && position() == top) listState.scrollToItem(at.index, at.offset)
        }
        snapshotFlow { position() }.collect { report(it) }
    }
    KeepPlace(listState)
}

/**
 * A list at its end slides down when it gets taller. When it is as low as before within a second, it
 * goes back: some phones (HyperOS) take the bottom bar away for a moment when dark mode changes.
 */
@Composable
internal fun KeepPlace(listState: LazyListState) {
    LaunchedEffect(listState) {
        fun position() = ScrollPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        var last: Seen? = null
        var slid: Slid? = null
        snapshotFlow { Seen(position(), listState.layoutInfo.viewportSize.height, listState.isScrollInProgress) }.collect { now ->
            val before = last
            val back = slid
            last = now
            when {
                now.moving || back?.since?.let { it.elapsedNow() > 1.seconds } == true -> slid = null
                back != null && now.height <= back.from.height -> {
                    slid = null
                    if (now.at == back.to && !listState.isScrollInProgress) listState.scrollToItem(back.from.at.index, back.from.at.offset)
                }
                before != null && now.height > before.height && now.at != before.at ->
                    slid = Slid(back?.from ?: before, now.at, TimeSource.Monotonic.markNow())
            }
        }
    }
}

/** What [KeepPlace] last saw of its list. */
private data class Seen(val at: ScrollPosition, val height: Int, val moving: Boolean)

/** The list slid [to] another place because it got taller, not because someone moved it. */
private class Slid(val from: Seen, val to: ScrollPosition, val since: TimeMark)
