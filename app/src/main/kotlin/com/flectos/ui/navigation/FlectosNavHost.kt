package com.flectos.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Composable
fun FlectosNavHost(
    loginViewModel: LoginViewModel = hiltViewModel(),
    openChat: StateFlow<String?> = MutableStateFlow(null),
    onChatOpened: () -> Unit = {},
    onLoggedIn: () -> Unit = {},
    isLocked: StateFlow<Boolean> = MutableStateFlow(false),
    /** Il DB non si apre con quello che abbiamo: LockScreen deve dirlo e offrire
     *  l'unica uscita possibile come scelta esplicita, non come effetto laterale. */
    dbUnreadable: StateFlow<Boolean> = MutableStateFlow(false),
    onUnlocked: (passphrase: ByteArray) -> Unit = {},
    onLockLogout: () -> Unit = {},
) {
    val navController = rememberNavController()
    val isLoggedIn by loginViewModel.isLoggedIn.collectAsState()
    val chatToOpen by openChat.collectAsState()
    val isAppLocked by isLocked.collectAsState()
    val dbNonApribile by dbUnreadable.collectAsState()

    // Deep-link da notifica: naviga alla chat/gruppo solo quando sbloccato.
    LaunchedEffect(chatToOpen, isLoggedIn, isAppLocked) {
        val target = chatToOpen
        if (target != null && isLoggedIn && !isAppLocked) {
            val isGroupId = target.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))
            if (isGroupId) {
                navController.navigate("group/$target")
            } else {
                navController.navigate("chat/$target")
            }
            onChatOpened()
        }
    }

    // Contatto da link `nostr:` o da Condividi: torna alla home, dove la lista
    // conversazioni apre "Nuova chat" gia' compilato. Aspetta accesso e sblocco.
    val incomingContact by IncomingContact.pending.collectAsState()
    LaunchedEffect(incomingContact, isLoggedIn, isAppLocked) {
        if (incomingContact != null && isLoggedIn && !isAppLocked) {
            navController.navigate("home") {
                popUpTo("home") { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Il NavHost non viene composto durante il blocco biometrico: nessun ViewModel
        // che dipende dal DB viene creato prima che DatabaseHolder sia inizializzato.
        if (!isAppLocked) {
            NavHost(
                navController = navController,
                startDestination = if (isLoggedIn) "home" else "login"
            ) {
                composable("login") {
                    LoginScreen(onLoginSuccess = {
                        onLoggedIn()
                        navController.navigate("home") {
                            popUpTo("login") { inclusive = true }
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
                        onBack = { navController.popBackStack() }
                    )
                }

                composable("new_group") {
                    NewGroupScreen(
                        onBack = { navController.popBackStack() },
                        onCreated = {
                            navController.navigate("home") {
                                popUpTo("home") { inclusive = true }
                            }
                        }
                    )
                }
            }
        }

        // La chiamata sta FUORI dal NavHost: deve poter comparire da qualunque
        // schermata, e non è una destinazione di navigazione — tornarci col tasto
        // indietro non avrebbe senso. Ultimo figlio del Box, quindi sopra a tutto
        // tranne il blocco: con l'app bloccata non si risponde a niente, o la
        // schermata di chiamata diventerebbe un modo per scavalcare la biometrica.
        if (isLoggedIn && !isAppLocked) {
            CallOverlay()
        }

        if (isAppLocked) {
            LockScreen(
                dbUnreadable = dbNonApribile,
                onUnlocked = onUnlocked,
                onLogout = {
                    onLockLogout()
                    navController.navigate("login") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
    }
}
