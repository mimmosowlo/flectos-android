package com.flectos.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.flectos.ui.auth.LockScreen
import com.flectos.ui.auth.LoginScreen
import com.flectos.ui.auth.LoginViewModel
import com.flectos.ui.calls.CallOverlay
import com.flectos.ui.chat.ChatScreen
import com.flectos.ui.chat.GroupChatScreen
import com.flectos.ui.chat.GroupInfoScreen
import com.flectos.ui.chat.NewGroupScreen
import com.flectos.ui.drive.DriveScreen
import com.flectos.ui.nip05.Nip05Screen
import com.flectos.ui.profile.ProfileEditScreen
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val GROUP_UUID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

@Composable
fun FlectosNavHost(
    loginViewModel: LoginViewModel = hiltViewModel(),
    openChat: StateFlow<String?> = MutableStateFlow(null),
    onChatOpened: () -> Unit = {},
    onLoggedIn: (onReady: () -> Unit) -> Unit = { it() },
    startupReady: StateFlow<Boolean> = MutableStateFlow(true),
    isLocked: StateFlow<Boolean> = MutableStateFlow(false),
    /** Il DB non si apre con quello che abbiamo: LockScreen deve dirlo e offrire
     *  l'unica uscita possibile come scelta esplicita, non come effetto laterale. */
    dbUnreadable: StateFlow<Boolean> = MutableStateFlow(false),
    onUnlocked: (passphrase: ByteArray) -> Unit = {},
    onLockLogout: () -> Unit = {},
    telefonoBloccato: StateFlow<Boolean> = MutableStateFlow(false),
    /** C'è una chiamata da mostrare (squillo, in uscita, in corso). */
    chiamataVisibile: StateFlow<Boolean> = MutableStateFlow(false),
) {
    val navController = rememberNavController()
    val isLoggedIn by loginViewModel.isLoggedIn.collectAsStateWithLifecycle()
    val chatToOpen by openChat.collectAsStateWithLifecycle()
    val isStartupReady by startupReady.collectAsStateWithLifecycle()
    val isAppLocked by isLocked.collectAsStateWithLifecycle()
    val dbNonApribile by dbUnreadable.collectAsStateWithLifecycle()
    val sopraTelefonoBloccato by telefonoBloccato.collectAsStateWithLifecycle()
    val inChiamata by chiamataVisibile.collectAsStateWithLifecycle()

    // Deep-link da notifica: naviga alla chat/gruppo solo quando sbloccato.
    // Con il NavHost non composto (avvio in corso, blocco app o telefono) navigate() lancia.
    val navigabile = isStartupReady && !isAppLocked && !sopraTelefonoBloccato
    LaunchedEffect(chatToOpen, isLoggedIn, navigabile) {
        val target = chatToOpen
        if (target != null && isLoggedIn && navigabile) {
            val isGroupId = target.matches(GROUP_UUID_REGEX)
            if (isGroupId) {
                navController.navigate("group/$target") { launchSingleTop = true }
            } else {
                navController.navigate("chat/$target") { launchSingleTop = true }
            }
            onChatOpened()
        }
    }

    // Contatto da link `nostr:` o contenuto condiviso da un'altra app (`ACTION_SEND`):
    // torna alla home, dove la lista conversazioni apre il dialog di conferma.
    // Aspetta accesso e sblocco.
    val incomingContact by IncomingContact.pending.collectAsStateWithLifecycle()
    val incomingShare by IncomingShare.pendingPick.collectAsStateWithLifecycle()
    LaunchedEffect(incomingContact, incomingShare, isLoggedIn, navigabile) {
        if ((incomingContact != null || incomingShare != null) && isLoggedIn && navigabile) {
            navController.navigate("home") {
                popUpTo("home") { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Il NavHost non viene composto durante il blocco biometrico: nessun ViewModel
        // che dipende dal DB viene creato prima che DatabaseHolder sia inizializzato.
        //
        // Né sopra il blocco del telefono (D2): ogni AlertDialog/ModalBottomSheet
        // aperto da una schermata è una FINESTRA a sé, sopra la nostra, e passerebbe
        // sopra qualunque velo disegnato qui. Un dialogo lasciato aperto (chiave,
        // backup, link Drive) comparirebbe sopra il blocco del telefono appena
        // qualcuno chiama. Se il NavHost non c'è, non c'è nemmeno il dialogo.
        // Il back stack vive nel NavController e torna com'era allo sblocco.
        if (!isStartupReady) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        } else if (!isAppLocked && !sopraTelefonoBloccato) {
            val reducedMotion = LocalReducedMotion.current
            NavHost(
                navController = navController,
                startDestination = if (isLoggedIn) "home" else "login",
                enterTransition = {
                    if (reducedMotion) EnterTransition.None
                    else fadeIn(tween(220, easing = FlectosMotion.OutExpo)) +
                        slideInHorizontally(tween(240, easing = FlectosMotion.OutExpo)) { it / 7 }
                },
                exitTransition = {
                    if (reducedMotion) ExitTransition.None
                    else fadeOut(tween(170)) +
                        slideOutHorizontally(tween(220, easing = FlectosMotion.OutQuart)) { -it / 10 }
                },
                popEnterTransition = {
                    if (reducedMotion) EnterTransition.None
                    else fadeIn(tween(200, easing = FlectosMotion.OutExpo)) +
                        slideInHorizontally(tween(240, easing = FlectosMotion.OutExpo)) { -it / 10 }
                },
                popExitTransition = {
                    if (reducedMotion) ExitTransition.None
                    else fadeOut(tween(170)) +
                        slideOutHorizontally(tween(220, easing = FlectosMotion.OutQuart)) { it / 7 }
                },
            ) {
                composable("login") {
                    LoginScreen(onLoginSuccess = {
                        onLoggedIn {
                            navController.navigate("home") {
                                popUpTo("login") { inclusive = true }
                            }
                        }
                    })
                }

                composable("home") {
                    HomeShell(
                        onOpenChat = { pubkey, messageId ->
                            if (messageId != null) {
                                navController.navigate("chat/$pubkey?messageId=$messageId")
                            } else {
                                navController.navigate("chat/$pubkey")
                            }
                        },
                        onOpenGroup = { groupId, messageId ->
                            navController.navigate("group/$groupId" + (messageId?.let { "?messageId=$it" } ?: ""))
                        },
                        onNewGroup = { navController.navigate("new_group") },
                        onOpenNip05 = { navController.navigate("nip05") },
                        onOpenProfileEdit = { navController.navigate("profile_edit") },
                        onOpenDrive = { navController.navigate("drive") },
                        onAddAccount = { navController.navigate("login") },
                        onLogout = {
                            IncomingShare.clearAll()
                            navController.navigate("login") {
                                popUpTo(0) { inclusive = true }
                            }
                        },
                    )
                }

                composable(
                    route = "chat/{pubkey}?messageId={messageId}",
                    arguments = listOf(
                        navArgument("pubkey") { type = NavType.StringType },
                        navArgument("messageId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { backStackEntry ->
                    val pubkey = backStackEntry.arguments?.getString("pubkey") ?: return@composable
                    ChatScreen(
                        onBack = { navController.popBackStack() }
                    )
                }

                composable("profile_edit") {
                    ProfileEditScreen(onBack = { navController.popBackStack() })
                }

                composable("drive") {
                    DriveScreen(onBack = { navController.popBackStack() })
                }

                composable("nip05") {
                    Nip05Screen(onBack = { navController.popBackStack() })
                }

                composable(
                    route = "group/{groupId}?messageId={messageId}",
                    arguments = listOf(
                        navArgument("groupId") { type = NavType.StringType },
                        navArgument("messageId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    )
                ) { backStackEntry ->
                    val groupId = backStackEntry.arguments?.getString("groupId") ?: return@composable
                    GroupChatScreen(
                        groupId = groupId,
                        initialMessageId = backStackEntry.arguments?.getString("messageId"),
                        onBack = { navController.popBackStack() },
                        onOpenInfo = { navController.navigate("group/$groupId/info") }
                    )
                }

                composable(
                    route = "group/{groupId}/info",
                    arguments = listOf(navArgument("groupId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val groupId = backStackEntry.arguments?.getString("groupId") ?: return@composable
                    GroupInfoScreen(
                        groupId = groupId,
                        onBack = { navController.popBackStack() },
                        onLeftGroup = { navController.popBackStack("home", inclusive = false) }
                    )
                }

                composable("new_group") {
                    NewGroupScreen(
                        onBack = { navController.popBackStack() },
                        onCreated = { groupId ->
                            // Dritti nella chat del gruppo appena creato; indietro
                            // si torna alla lista, non al modulo di creazione.
                            navController.navigate("group/$groupId") {
                                popUpTo("home")
                            }
                        }
                    )
                }
            }
        }

        // Telefono bloccato mentre siamo visibili: succede solo per una chiamata
        // mostrata sopra il blocco del telefono (D2). Il resto dell'app non deve
        // vedersi nemmeno per un fotogramma, ad esempio fra la fine della chiamata
        // e il momento in cui il sistema ci rimette dietro il blocco.
        if (sopraTelefonoBloccato) {
            Box(Modifier.fillMaxSize().background(Color.Black))
        }

        if (isAppLocked) {
            LockScreen(
                dbUnreadable = dbNonApribile,
                // Il prompt biometrico è una finestra di sistema: aperto durante una
                // chiamata coprirebbe Rispondi e Riaggancia. Parte a chiamata finita.
                // Anche a telefono ancora bloccato: a chiamata finita passa un istante
                // prima che il sistema ci rimetta dietro il blocco, e il prompt si
                // aprirebbe lì sopra.
                rimandaPrompt = inChiamata || sopraTelefonoBloccato,
                onUnlocked = onUnlocked,
                // Niente navigate: a freddo il NavHost non è composto e lanciava
                // (A-UX-1). onLockLogout riavvia il processo, che riparte dal login.
                onLogout = onLockLogout,
            )
        }

        // La chiamata sta FUORI dal NavHost: deve poter comparire da qualunque
        // schermata, e non è una destinazione di navigazione. Ultimo figlio del
        // Box, quindi sopra a TUTTO, blocco compreso (decisione D2, come il
        // telefono normale): si risponde e si parla senza impronta, ma la
        // schermata di chiamata non porta da nessuna parte — chat, contatti e
        // impostazioni restano dietro il blocco, e a chiamata finita resta lui.
        if (isLoggedIn) {
            CallOverlay(
                sopraTelefonoBloccato = sopraTelefonoBloccato,
                consentiRiduci = !sopraTelefonoBloccato && !isAppLocked,
            )
        }
    }
}
