package com.mindful.app.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.mindful.app.presentation.dashboard.DashboardScreen
import com.mindful.app.presentation.deviceconnection.DeviceConnectionScreen
import com.mindful.app.presentation.history.HistoryScreen
import com.mindful.app.presentation.login.ForgotPasswordScreen
import com.mindful.app.presentation.login.LoginScreen
import com.mindful.app.presentation.login.SignUpScreen
import com.mindful.app.presentation.profile.ProfileScreen
import com.mindful.app.presentation.insights.InsightsScreen
import com.mindful.app.presentation.livemonitor.LiveMonitorScreen

/**
 * The application's navigation graph.
 *
 * It holds only the destinations that are implemented.
 */
@Composable
fun AimhNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController = navController,
        startDestination = AimhDestination.Login.route,
        modifier = modifier
    ) {
        composable(route = AimhDestination.Login.route) {
            LoginScreen(
                onForgotPassword = {
                    navController.navigate(AimhDestination.ForgotPassword.route)
                },
                onSignUp = {
                    navController.navigate(AimhDestination.SignUp.route)
                },
                onSignedIn = {
                    navController.navigate(AimhBottomDestination.Dashboard.route) {
                        popUpTo(AimhDestination.Login.route) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(route = AimhBottomDestination.Dashboard.route) {
            DashboardScreen(
                onOpenDeviceConnection = {
                    navController.navigate(AimhDestination.DeviceConnection.route)
                },
                onOpenLiveMonitor = {
                    navController.navigate(AimhBottomDestination.LiveMonitor.route) {
                        popUpTo(AimhBottomDestination.Dashboard.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            )
        }

        composable(route = AimhBottomDestination.LiveMonitor.route) {
            LiveMonitorScreen(
                onOpenDeviceConnection = {
                    navController.navigate(AimhDestination.DeviceConnection.route)
                }
            )
        }

        composable(route = AimhBottomDestination.Insights.route) {
            InsightsScreen()
        }

        composable(route = AimhBottomDestination.History.route) {
            HistoryScreen()
        }

        composable(route = AimhDestination.ForgotPassword.route) {
            ForgotPasswordScreen(onBackToSignIn = { navController.popBackStack() })
        }

        composable(route = AimhDestination.SignUp.route) {
            SignUpScreen(onBackToSignIn = { navController.popBackStack() })
        }

        composable(route = AimhBottomDestination.Profile.route) {
            ProfileScreen(
                onOpenDeviceConnection = {
                    navController.navigate(AimhDestination.DeviceConnection.route)
                },
                onSignOut = {
                    navController.navigate(AimhDestination.Login.route) {
                        popUpTo(navController.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onOpenStudyProfile = { navController.navigate(AimhDestination.StudyProfile.route) },
                onOpenPrivacy = { navController.navigate(AimhDestination.PrivacyData.route) },
                onOpenHelp = { navController.navigate(AimhDestination.Help.route) }
            )
        }

        composable(route = AimhDestination.StudyProfile.route) {
            com.mindful.app.presentation.profile.StudyProfileScreen(onBack = { navController.popBackStack() })
        }

        composable(route = AimhDestination.PrivacyData.route) {
            com.mindful.app.presentation.profile.PrivacyDataScreen(onBack = { navController.popBackStack() })
        }

        composable(route = AimhDestination.Help.route) {
            com.mindful.app.presentation.profile.HelpScreen(onBack = { navController.popBackStack() })
        }

        composable(route = AimhDestination.DeviceConnection.route) {
            DeviceConnectionScreen(
                onNavigateBack = { navController.popBackStack() },
                onOpenLive = {
                    // Back to Live when this screen was opened from it (restoring Live's saved tab
                    // stack would bring this screen straight back); otherwise switch tabs as the
                    // bottom bar does, which keeps Live's buffers and their stale/no-data state.
                    if (!navController.popBackStack(AimhBottomDestination.LiveMonitor.route, inclusive = false)) {
                        navController.navigate(AimhBottomDestination.LiveMonitor.route) {
                            popUpTo(AimhBottomDestination.Dashboard.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                }
            )
        }
    }
}
