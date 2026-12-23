package com.flectos.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.delay

/** Evidenzia tutte le occorrenze case-insensitive di [query] preservando gli stili esistenti. */
internal fun highlightSearchQuery(
    base: AnnotatedString,
    query: String,
    isOwn: Boolean,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return base
    val text = base.text
    var pos = text.indexOf(needle, startIndex = 0, ignoreCase = true)
    if (pos < 0) return base
    val style = if (isOwn) {
        SpanStyle(background = Color(0xFFFCD34D), color = Color(0xFF111827))
    } else {
        SpanStyle(background = Color(0xFFFDE68A), color = Color(0xFF111827))
    }
    return buildAnnotatedString {
        append(base)
        while (pos >= 0) {
            addStyle(style, pos, (pos + needle.length).coerceAtMost(text.length))
            pos = text.indexOf(needle, startIndex = pos + needle.length, ignoreCase = true)
        }
    }
}

@Composable
internal fun ChatSearchBar(
    onSearch: suspend (String) -> List<MessageEntity>,
    onJumpToMessage: (String) -> Unit,
    onQueryChange: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    val textFieldState = rememberTextFieldState()
    val query = textFieldState.text.toString()
    var matches by remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    DisposableEffect(Unit) {
        onDispose { onQueryChange("") }
    }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        onQueryChange(trimmed)
        if (trimmed.isEmpty()) {
            matches = emptyList()
            index = 0
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(180)
        val found = runCatching { onSearch(trimmed) }.getOrDefault(emptyList())
        matches = found
        index = 0
        searching = false
        found.firstOrNull()?.let { onJumpToMessage(it.id) }
    }

    fun step(delta: Int) {
        if (matches.isEmpty()) return
        val next = (index + delta + matches.size) % matches.size
        index = next
        onJumpToMessage(matches[next].id)
    }

    Surface(color = MaterialTheme.colorScheme.surface) {
        androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                BasicTextField(
                    state = textFieldState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorator = { inner ->
                        if (textFieldState.text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.chat_search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .focusRequester(focusRequester),
                )
                if (query.isNotBlank()) {
                    Text(
                        text = when {
                            searching -> "…"
                            matches.isNotEmpty() -> "${index + 1}/${matches.size}"
                            else -> "0"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                IconButton(
                    onClick = { step(1) },
                    enabled = matches.size >= 2,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.chat_search_prev),
                    )
                }
                IconButton(
                    onClick = { step(-1) },
                    enabled = matches.size >= 2,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.chat_search_next),
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.common_close),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }
    }
}
