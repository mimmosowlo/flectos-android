package com.flectos.ui.chat

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion

/**
 * Testa della lista: niente pulsanti, il caricamento e' continuo allo
 * scorrimento. Mostra solo l'attesa mentre arrivano i messaggi precedenti.
 */
@Composable
internal fun HistoryStartLoading(history: ChatHistoryWindow) {
    if (history.loading && history.messages.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    } else Spacer(Modifier.height(0.dp))
}

/** Il solo controllo della cronologia: torna agli ultimi messaggi. */
@Composable
internal fun JumpToLatestButton(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unreadCount: Int = 0,
) {
    val reducedMotion = LocalReducedMotion.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reducedMotion) EnterTransition.None
        else scaleIn(initialScale = 0.85f, animationSpec = tween(160, easing = FlectosMotion.OutExpo)) + fadeIn(tween(160)),
        exit = if (reducedMotion) ExitTransition.None
        else scaleOut(targetScale = 0.85f, animationSpec = tween(120)) + fadeOut(tween(120)),
    ) {
        val description = if (unreadCount > 0) {
            pluralStringResource(R.plurals.chat_jump_latest_unread, unreadCount, unreadCount)
        } else {
            stringResource(R.string.chat_history_latest)
        }
        Box {
            SmallFloatingActionButton(
                onClick = onClick,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, FloatingActionButtonDefaults.smallShape),
            ) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = description)
            }
            if (unreadCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-6).dp),
                ) {
                    Text(
                        text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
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
    onExtendOlder: () -> Unit = {},
    onExtendNewer: () -> Unit = {},
    onResumeFollowing: () -> Unit = {},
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
    val older by androidx.compose.runtime.rememberUpdatedState(onExtendOlder)
    val newer by androidx.compose.runtime.rememberUpdatedState(onExtendNewer)
    val resume by androidx.compose.runtime.rememberUpdatedState(onResumeFollowing)
    // Caricamento continuo: vicino a un bordo, e solo durante un gesto
    // dell'utente, la finestra scorre di mezza pagina. In fondo all'ultima
    // finestra si torna a seguire i messaggi nuovi.
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            val layout = listState.layoutInfo
            val user = listState.isScrollInProgress && !programmatic
            val first = layout.visibleItemsInfo.firstOrNull()?.index ?: 0
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            Triple(user, first <= HISTORY_EDGE_ITEMS, last >= layout.totalItemsCount - 1 - HISTORY_EDGE_ITEMS)
        }.collect { (user, nearStart, nearEnd) ->
            val h = currentHistory
            if (!user || h.loading || landed != h.generation) return@collect
            when {
                nearStart && h.hasOlder -> older()
                nearEnd && h.hasNewer -> newer()
                nearEnd && !h.followingLatest -> resume()
            }
        }
    }
    // Seguendo gli ultimi messaggi, una bolla che cresce dopo l'atterraggio
    // (immagine caricata) non deve staccare la vista dal fondo.
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index to it.size } 
        }.collect {
            val h = currentHistory
            if (!h.followingLatest || h.loading || landed != h.generation || listState.isScrollInProgress) return@collect
            val layout = listState.layoutInfo
            val lastItem = layout.visibleItemsInfo.lastOrNull() ?: return@collect
            if (lastItem.index >= layout.totalItemsCount - 2 &&
                lastItem.offset + lastItem.size > layout.viewportEndOffset) {
                programmatic = true
                try { listState.scrollToItem(lastItem.index, Int.MAX_VALUE) } finally { programmatic = false }
            }
        }
    }
}

/** Elementi dal bordo della finestra a cui parte il caricamento continuo. */
private const val HISTORY_EDGE_ITEMS = 8
