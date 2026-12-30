package com.flectos.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import android.widget.Toast
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.util.ErroreUi

@Composable
internal fun ChatErrorBanner(
    error: ErroreUi?,
    onDismiss: () -> Unit,
    actionLabelRes: Int? = null,
    onAction: (() -> Unit)? = null,
) {
    if (error == null) return
    val hasAction = actionLabelRes != null && onAction != null
    Surface(color = MaterialTheme.colorScheme.errorContainer) {
        if (hasAction) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(error.messaggio, error.dettaglio.orEmpty()),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onAction) {
                        Text(stringResource(actionLabelRes))
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_ok))
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                Arrangement.SpaceBetween,
                Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(error.messaggio, error.dettaglio.orEmpty()),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) }
            }
        }
    }
}

@Composable
internal fun GroupActionErrorToast(
    error: ErroreUi?,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
) {
    val resources = LocalResources.current
    LaunchedEffect(error) {
        if (error != null) {
            snackbarHostState.showSnackbar(
                message = resources.getString(error.messaggio, error.dettaglio.orEmpty()),
                duration = SnackbarDuration.Long,
            )
            onDismiss()
        }
    }
}
