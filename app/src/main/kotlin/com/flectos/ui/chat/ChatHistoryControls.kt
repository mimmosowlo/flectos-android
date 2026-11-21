package com.flectos.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.flectos.R

@Composable
internal fun HistoryStartControls(history: ChatHistoryWindow, onOlder: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onOlder, enabled = history.hasOlder && !history.loading) {
            Text(stringResource(R.string.chat_history_older))
        }
        if (history.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

@Composable
internal fun HistoryEndControls(history: ChatHistoryWindow, onNewer: () -> Unit, onLatest: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = onNewer, enabled = history.hasNewer && !history.loading) {
            Text(stringResource(R.string.chat_history_newer))
        }
        if (!history.followingLatest) TextButton(onClick = onLatest, enabled = !history.loading) {
            Text(stringResource(R.string.chat_history_latest))
        }
    }
}

@Composable
internal fun HistoryMissingToast(missing: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val message = stringResource(R.string.chat_history_missing)
    LaunchedEffect(missing) {
        if (missing) { Toast.makeText(context, message, Toast.LENGTH_LONG).show(); onDismiss() }
    }
}

/** Shared page landing/follow behavior; stable LazyColumn keys preserve media anchors. */
@Composable
internal fun HistoryListScroll(
    history: ChatHistoryWindow,
    listState: androidx.compose.foundation.lazy.LazyListState,
    lastIndex: Int,
    optimistic: Boolean,
    indexOfMessage: (String) -> Int?,
    onPauseFollowing: () -> Unit,
    onHighlight: (String) -> Unit,
) {
    var landed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(-1L) }
    var programmatic by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val currentHistory by androidx.compose.runtime.rememberUpdatedState(history)
    val pause by androidx.compose.runtime.rememberUpdatedState(onPauseFollowing)
    LaunchedEffect(history.generation, history.loading, history.messages.lastOrNull()?.id, lastIndex, optimistic) {
        if (history.loading || history.messages.isEmpty()) return@LaunchedEffect
        programmatic = true
        try {
            if (landed != history.generation) {
                val index = when (history.landing) {
                    HistoryLanding.TARGET -> history.targetId?.let(indexOfMessage) ?: lastIndex
                    HistoryLanding.START -> 1
                    HistoryLanding.END -> lastIndex
                    HistoryLanding.KEEP -> null
                }
                if (index != null) listState.scrollToItem(index.coerceAtLeast(0))
                landed = history.generation
                if (history.landing == HistoryLanding.TARGET) history.targetId?.let(onHighlight)
            } else if (history.followingLatest || optimistic) {
                listState.animateScrollToItem(lastIndex.coerceAtLeast(0))
            }
        } finally { programmatic = false }
    }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            val layout = listState.layoutInfo
            listState.isScrollInProgress && !programmatic &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) < layout.totalItemsCount - 3
        }.collect { away ->
            if (away && landed == currentHistory.generation && !currentHistory.loading) pause()
        }
    }
}
