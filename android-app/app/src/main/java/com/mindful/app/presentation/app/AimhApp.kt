package com.mindful.app.presentation.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mindful.app.presentation.components.AimhBottomNavigation
import com.mindful.app.presentation.navigation.AimhBottomDestination
import com.mindful.app.presentation.navigation.AimhNavHost

/**
 * The application shell: a navigation bar for the primary destinations, and the
 * navigation graph beneath it.
 *
 * The bar appears only on the primary destinations, so sign-in and the
 * secondary screens are shown without it.
 */
@Composable
fun AimhApp(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController()
) {
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route

    Scaffold(
        modifier = modifier.fillMaxSize(),
        bottomBar = {
            if (AimhBottomDestination.isBottomDestination(currentRoute)) {
                AimhBottomNavigation(
                    currentRoute = currentRoute,
                    onDestinationSelected = navController::navigateToBottomDestination
                )
            }
        }
    ) { contentPadding ->
        AimhNavHost(
            navController = navController,
            modifier = Modifier.padding(contentPadding)
        )
    }
}

/**
 * Switches to a primary destination without stacking duplicate entries, keeping
 * each destination's own scroll and selection state.
 *
 * The stack is unwound to the dashboard rather than to the graph's start
 * destination, because the start destination is the sign-in screen and the
 * primary destinations must never fall back to it.
 */
private fun NavHostController.navigateToBottomDestination(destination: AimhBottomDestination) {
    navigate(destination.route) {
        popUpTo(AimhBottomDestination.Dashboard.route) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
