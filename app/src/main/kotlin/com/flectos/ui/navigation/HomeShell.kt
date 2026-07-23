package com.flectos.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.flectos.ui.contacts.ContactsScreen
import com.flectos.ui.conversations.ConversationListScreen
import com.flectos.ui.settings.SettingsScreen

// Shell "home" con bottom NavBar Material 3 persistente (Chat · Rubrica ·
// Impostazioni), come da mockup di restyle. Le tre schermate sono tab dentro un
// unico Scaffold; chat, gruppi e le sotto-pagine (NIP-05, profilo, login/aggiungi
// account) restano push a schermo pieno gestite da FlectosNavHost.

private enum class HomeTab(val label: String, val filled: ImageVector, val outlined: ImageVector) {
    CHAT("Chat", Icons.AutoMirrored.Filled.Chat, Icons.AutoMirrored.Outlined.Chat),
    CONTACTS("Rubrica", Icons.Filled.Contacts, Icons.Outlined.Contacts),
    SETTINGS("Impostazioni", Icons.Filled.Settings, Icons.Outlined.Settings),
}

@Composable
fun HomeShell(
    onOpenChat: (pubkey: String, messageId: String?) -> Unit,
    onOpenGroup: (groupId: String) -> Unit,
    onNewGroup: () -> Unit,
    onOpenNip05: () -> Unit,
    onOpenProfileEdit: () -> Unit,
    onOpenDrive: () -> Unit,
    onAddAccount: () -> Unit,
    onLogout: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.CHAT) }

    // Il back di sistema riporta alla tab Chat prima di uscire dall'app.
    BackHandler(enabled = tab != HomeTab.CHAT) { tab = HomeTab.CHAT }

    Scaffold(
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { t ->
                    val selected = t == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { tab = t },
                        icon = { Icon(if (selected) t.filled else t.outlined, t.label) },
                        label = { Text(t.label) },
                    )
                }
            }
        }
    ) { pad ->
        // I singoli screen mantengono il proprio Scaffold (top bar per-tab) con
        // contentWindowInsets a 0: qui riserviamo status bar + nav bar via `pad`.
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                HomeTab.CHAT -> ConversationListScreen(
                    onOpenChat = onOpenChat,
                    onOpenGroup = onOpenGroup,
                    onNewGroup = onNewGroup,
                )
                HomeTab.CONTACTS -> ContactsScreen(
                    onOpenChat = { pubkey -> onOpenChat(pubkey, null) },
                )
                HomeTab.SETTINGS -> SettingsScreen(
                    onLogout = onLogout,
                    onOpenNip05 = onOpenNip05,
                    onOpenProfileEdit = onOpenProfileEdit,
                    onOpenDrive = onOpenDrive,
                    onAddAccount = onAddAccount,
                )
            }
        }
    }
}
