package com.mindful.app.presentation.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.graphics.vector.ImageVector
import com.mindful.app.R

/**
 * Every destination the AIMH navigation graph can show.
 */
sealed class AimhDestination(
    val route: String,
    @StringRes val titleResId: Int
) {
    data object Login : AimhDestination(
        route = "login",
        titleResId = R.string.login_sign_in
    )

    data object ForgotPassword : AimhDestination(
        route = "forgot_password",
        titleResId = R.string.forgot_title
    )

    data object SignUp : AimhDestination(
        route = "sign_up",
        titleResId = R.string.signup_title
    )

    data object DeviceConnection : AimhDestination(
        route = "device_connection",
        titleResId = R.string.destination_device_connection
    )

    data object StudyProfile : AimhDestination(
        route = "study_profile",
        titleResId = R.string.study_profile_title
    )

    data object PrivacyData : AimhDestination(
        route = "privacy_data",
        titleResId = R.string.privacy_title
    )

    data object Help : AimhDestination(
        route = "help",
        titleResId = R.string.help_title
    )
}

/**
 * The destinations reachable from the bottom navigation bar.
 *
 * Only implemented destinations belong here.
 */
sealed class AimhBottomDestination(
    route: String,
    @StringRes titleResId: Int,
    val icon: ImageVector,
    @StringRes navLabelResId: Int = titleResId
) : AimhDestination(route, titleResId) {

    /** The label used in the navigation bar, kept short so it never wraps. */
    @StringRes
    val navLabelResId: Int = navLabelResId


    data object Dashboard : AimhBottomDestination(
        route = "dashboard",
        titleResId = R.string.destination_dashboard,
        icon = Icons.Filled.Home
    )

    data object LiveMonitor : AimhBottomDestination(
        route = "live_monitor",
        titleResId = R.string.destination_live_monitor,
        icon = Icons.Filled.Favorite,
        navLabelResId = R.string.destination_live_monitor_short
    )

    data object Insights : AimhBottomDestination(
        route = "insights",
        titleResId = R.string.destination_insights,
        icon = Icons.Filled.Info
    )

    data object History : AimhBottomDestination(
        route = "history",
        titleResId = R.string.destination_history,
        icon = Icons.Filled.DateRange
    )

    data object Profile : AimhBottomDestination(
        route = "profile",
        titleResId = R.string.destination_profile,
        icon = Icons.Filled.Person
    )

    companion object {
        val all: List<AimhBottomDestination> =
            listOf(Dashboard, LiveMonitor, Insights, History, Profile)

        fun isBottomDestination(route: String?): Boolean = all.any { it.route == route }
    }
}
