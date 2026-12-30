package com.flectos.ui.navigation

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.ui.calls.CallsScreen
import com.flectos.ui.calls.CallsViewModel
import com.flectos.ui.contacts.ContactsScreen
import com.flectos.ui.conversations.ConversationListScreen
import com.flectos.ui.settings.SettingsScreen
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.ui.update.UpdateBanner

// Shell "home" con bottom NavBar Material 3 persistente (Chat · Chiamate ·
// Rubrica · Impostazioni). Le quattro schermate sono tab dentro un unico
// Scaffold; chat, gruppi e le sotto-pagine (NIP-05, profilo, login/aggiungi
// account) restano push a schermo pieno gestite da FlectosNavHost.

/**
 * L'etichetta di una tab e' una RISORSA, non una stringa.
 *
 * Il testo si legge in due posti — sotto l'icona e come descrizione per lo
 * screen reader — e con una stringa hardcoded quei due posti resterebbero
 * l'unico angolo dell'interfaccia a non cambiare lingua. `@StringRes` rende
 * impossibile dimenticarsene: un id che non esiste non compila.
 *
 * Nota per il guardiano: «Chat» non compare nelle sue segnalazioni, perche' la
 * parola e' identica in inglese. Il guardiano vede l'italiano, non l'hardcoded:
 * le stringhe che l'inglese e l'italiano scrivono uguale le prende solo la
 * rilettura a occhio.
 */
private enum class HomeTab(
    @StringRes val labelRes: Int,
    val filled: ImageVector,
    val outlined: ImageVector,
) {
    CHAT(R.string.nav_chat, Icons.AutoMirrored.Filled.Chat, Icons.AutoMirrored.Outlined.Chat),
    CALLS(R.string.nav_calls, Icons.Filled.Call, Icons.Outlined.Call),
    CONTACTS(R.string.nav_contacts, Icons.Filled.Contacts, Icons.Outlined.Contacts),
    SETTINGS(R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
}

@Composable
fun HomeShell(
    onOpenChat: (pubkey: String, messageId: String?) -> Unit,
    onOpenGroup: (groupId: String, messageId: String?) -> Unit,
    onNewGroup: () -> Unit,
    onOpenNip05: () -> Unit,
    onOpenProfileEdit: () -> Unit,
    onOpenDrive: () -> Unit,
    onAddAccount: () -> Unit,
    onLogout: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.CHAT) }
    val stateHolder = rememberSaveableStateHolder()
    val callsViewModel: CallsViewModel = hiltViewModel()
    val unreadMissedCalls by callsViewModel.unreadMissedCount.collectAsStateWithLifecycle()

    // Un contatto o file condiviso in arrivo si apre nella tab Chat.
    val incomingContact by IncomingContact.pending.collectAsStateWithLifecycle()
    val incomingShare by IncomingShare.pendingPick.collectAsStateWithLifecycle()
    LaunchedEffect(incomingContact, incomingShare) {
        if (incomingContact != null || incomingShare != null) tab = HomeTab.CHAT
    }

    // Il back di sistema riporta alla tab Chat prima di uscire dall'app.
    BackHandler(enabled = tab != HomeTab.CHAT) { tab = HomeTab.CHAT }

    Scaffold(
        bottomBar = {
            val reducedMotion = LocalReducedMotion.current
            Column {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    HomeTab.entries.forEach { t ->
                        val selected = t == tab
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected && !reducedMotion) 1.08f else 1f,
                            animationSpec = FlectosMotion.springSnappy(),
                            label = "nav_icon_scale_${t.name}",
                        )
                        // Si risolve UNA volta per voce: la stessa frase serve
                        // all'etichetta e alla descrizione dell'icona, e leggerla
                        // due volte vorrebbe dire poterla cambiare in un posto solo.
                        val etichetta = stringResource(t.labelRes)
                        val missedCd = if (t == HomeTab.CALLS && unreadMissedCalls > 0) {
                            "$etichetta, ${pluralStringResource(R.plurals.nav_calls_missed_cd, unreadMissedCalls, unreadMissedCalls)}"
                        } else {
                            null
                        }
                        NavigationBarItem(
                            selected = selected,
                            onClick = { tab = t },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                            ),
                            modifier = if (missedCd != null) {
                                Modifier.semantics { contentDescription = missedCd }
                            } else {
                                Modifier
                            },
                            icon = {
                                val iconModifier = Modifier.graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                                if (t == HomeTab.CALLS && unreadMissedCalls > 0) {
                                    BadgedBox(
                                        badge = {
                                            Badge {
                                                Text(if (unreadMissedCalls > 99) "99+" else unreadMissedCalls.toString())
                                            }
                                        }
                                    ) {
                                        Icon(
                                            if (selected) t.filled else t.outlined,
                                            contentDescription = null,
                                            modifier = iconModifier,
                                        )
                                    }
                                } else {
                                    Icon(
                                        if (selected) t.filled else t.outlined,
                                        contentDescription = null,
                                        modifier = iconModifier,
                                    )
                                }
                            },
                            label = { Text(etichetta) },
                        )
                    }
                }
            }
        }
    ) { pad ->
        // I singoli screen mantengono il proprio Scaffold (top bar per-tab) con
        // contentWindowInsets a 0: qui riserviamo status bar + nav bar via `pad`.
        Column(Modifier.fillMaxSize().padding(pad)) {
            UpdateBanner()
            Box(Modifier.weight(1f).fillMaxSize()) {
                stateHolder.SaveableStateProvider(tab) {
                    when (tab) {
                        HomeTab.CHAT -> ConversationListScreen(
                            onOpenChat = onOpenChat,
                            onOpenGroup = onOpenGroup,
                            onNewGroup = onNewGroup,
                            onOpenDrive = onOpenDrive,
                        )
                        HomeTab.CALLS -> CallsScreen(
                            onOpenChat = { pubkey -> onOpenChat(pubkey, null) },
                            viewModel = callsViewModel,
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
    }
}
