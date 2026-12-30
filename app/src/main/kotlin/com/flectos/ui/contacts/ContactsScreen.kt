package com.flectos.ui.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.ui.conversations.ProfileAvatar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    onOpenChat: (pubkey: String) -> Unit,
    viewModel: ContactsViewModel = hiltViewModel(),
) {
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val addError by viewModel.addError.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            // windowInsets = 0: la status bar è già riservata dallo Scaffold
            // esterno di HomeShell, altrimenti il TopAppBar la conta due volte.
            TopAppBar(
                title = { Text(stringResource(R.string.contacts_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0)
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; if (addError != null) viewModel.clearAddError() },
                    label = { Text(stringResource(R.string.contacts_add_hint)) },
                    singleLine = true,
                    isError = addError != null,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                val adding by viewModel.adding.collectAsStateWithLifecycle()
                Button(
                    onClick = { if (input.isNotBlank() && !adding) viewModel.addContact(input) { input = "" } },
                    enabled = input.isNotBlank() && !adding
                ) { Text(stringResource(R.string.contacts_add)) }
            }
            if (addError != null) {
                Text(
                    stringResource(addError!!),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (contacts.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        stringResource(R.string.contacts_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                var contactToRemove by remember { mutableStateOf<Pair<String, String>?>(null) }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(contacts, key = { it.pubkey }, contentType = { "contact" }) { c ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenChat(c.pubkey) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ProfileAvatar(
                                pubkey = c.pubkey,
                                pictureUrl = c.pictureUrl,
                                displayName = c.displayName,
                                size = 40.dp,
                                showExternalAvatars = showExternalAvatars
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                c.displayName,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            IconButton(onClick = { contactToRemove = c.pubkey to c.displayName }) {
                                Icon(
                                    Icons.Default.Delete, stringResource(R.string.common_remove),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
                contactToRemove?.let { (pubkey, label) ->
                    AlertDialog(
                        onDismissRequest = { contactToRemove = null },
                        title = { Text(stringResource(R.string.common_remove)) },
                        text = { Text(label) },
                        confirmButton = {
                            TextButton(onClick = {
                                contactToRemove = null
                                viewModel.removeContact(pubkey)
                            }) {
                                Text(stringResource(R.string.common_remove), color = MaterialTheme.colorScheme.error)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { contactToRemove = null }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }
            }
        }
    }
}
