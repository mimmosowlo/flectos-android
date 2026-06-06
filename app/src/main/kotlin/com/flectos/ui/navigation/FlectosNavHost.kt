package com.flectos.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.flectos.ui.auth.LoginScreen
import com.flectos.ui.auth.LoginViewModel
import com.flectos.ui.chat.ChatScreen
import com.flectos.ui.conversations.ConversationListScreen
import com.flectos.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Composable
fun FlectosNavHost(
    loginViewModel: LoginViewModel = hiltViewModel(),
    openChat: StateFlow<String?> = MutableStateFlow(null),
    onChatOpened: () -> Unit = {},
    onLoggedIn: () -> Unit = {}
) {
    val navController = rememberNavController()
    val isLoggedIn by loginViewModel.isLoggedIn.collectAsState()
    val chatToOpen by openChat.collectAsState()

    // Deep-link da notifica (S59): naviga alla chat richiesta, poi consuma l'evento.
    LaunchedEffect(chatToOpen, isLoggedIn) {
        val pubkey = chatToOpen
        if (pubkey != null && isLoggedIn) {
            navController.navigate("chat/$pubkey")
            onChatOpened()
        }
    }

    NavHost(
        navController = navController,
        startDestination = if (isLoggedIn) "conversations" else "login"
    ) {
        composable("login") {
            LoginScreen(onLoginSuccess = {
                onLoggedIn()   // S59: avvia il Foreground Service appena loggati
                navController.navigate("conversations") {
                    popUpTo("login") { inclusive = true }
                }
            })
        }

        composable("conversations") {
            ConversationListScreen(
                onOpenChat = { pubkey, messageId ->
                    if (messageId != null) {
                        navController.navigate("chat/$pubkey?messageId=$messageId")
                    } else {
                        navController.navigate("chat/$pubkey")
                    }
                },
                onOpenSettings = { navController.navigate("settings") }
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

        composable("settings") {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onLogout = {
                    navController.navigate("login") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
    }
}
