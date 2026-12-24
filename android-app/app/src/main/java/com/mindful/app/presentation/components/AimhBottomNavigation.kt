package com.mindful.app.presentation.components

import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mindful.app.presentation.navigation.AimhBottomDestination

/**
 * The application's primary navigation bar.
 */
@Composable
fun AimhBottomNavigation(
    currentRoute: String?,
    onDestinationSelected: (AimhBottomDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationBar(modifier = modifier) {
        AimhBottomDestination.all.forEach { destination ->
            val label = stringResource(destination.titleResId)
            val navLabel = stringResource(destination.navLabelResId)
            NavigationBarItem(
                selected = currentRoute == destination.route,
                onClick = { onDestinationSelected(destination) },
                icon = {
                    Icon(
                        imageVector = destination.icon,
                        contentDescription = label
                    )
                },
                label = { Text(text = navLabel, maxLines = 1) }
            )
        }
    }
}
