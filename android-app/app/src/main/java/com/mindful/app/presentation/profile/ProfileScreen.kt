package com.mindful.app.presentation.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.core.config.AimhBuildConfiguration
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing
import com.mindful.app.presentation.theme.MindpulseTheme

/**
 * The account and settings surface: device, study profile, privacy and data,
 * notifications, help, sign out and version.
 */
@Composable
fun ProfileScreen(
    onOpenDeviceConnection: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenStudyProfile: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    onOpenHelp: () -> Unit = {},
    viewModel: ProfileViewModel = androidx.hilt.navigation.compose.hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.lg))

        Text(
            text = stringResource(R.string.destination_profile),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))

        PatientHeader(state.profile.participantId, state.profile.operatorInitials)

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.profile_section_device),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))

        ProfileRow(
            iconResId = R.drawable.ic_metric_ecg,
            iconTint = MindpulseTheme.ecg,
            title = stringResource(R.string.profile_connected_device),
            subtitle = stringResource(R.string.profile_connected_device_subtitle),
            onClick = onOpenDeviceConnection
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.profile_section_about),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))

        ProfileRow(
            icon = Icons.Filled.Info,
            iconTint = MaterialTheme.colorScheme.primary,
            title = stringResource(R.string.profile_about),
            subtitle = stringResource(
                R.string.profile_version,
                AimhBuildConfiguration.versionName
            ),
            onClick = null
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.profile_section_study),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))
        ProfileRow(
            icon = Icons.Filled.Person,
            iconTint = MaterialTheme.colorScheme.primary,
            title = stringResource(R.string.profile_personal_information),
            subtitle = state.profile.participantId?.let { stringResource(R.string.profile_study_subtitle, it) }
                ?: stringResource(R.string.profile_study_subtitle_none),
            onClick = onOpenStudyProfile
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))
        ProfileRow(
            icon = Icons.Filled.Lock,
            iconTint = MaterialTheme.colorScheme.primary,
            title = stringResource(R.string.profile_privacy),
            subtitle = stringResource(R.string.profile_privacy_subtitle, state.savedRecordings),
            onClick = onOpenPrivacy
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))
        ProfileRow(
            icon = Icons.Filled.Notifications,
            iconTint = MaterialTheme.colorScheme.primary,
            title = stringResource(R.string.profile_notifications),
            subtitle = stringResource(R.string.profile_notifications_subtitle),
            onClick = {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
            }
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))
        ProfileRow(
            icon = Icons.Filled.Info,
            iconTint = MaterialTheme.colorScheme.primary,
            title = stringResource(R.string.profile_help),
            subtitle = stringResource(R.string.profile_help_subtitle),
            onClick = onOpenHelp
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        ProfileRow(
            icon = Icons.AutoMirrored.Filled.ExitToApp,
            iconTint = MaterialTheme.colorScheme.error,
            title = stringResource(R.string.profile_sign_out),
            subtitle = stringResource(R.string.profile_sign_out_subtitle),
            onClick = onSignOut
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

@Composable
private fun PatientHeader(participantId: String?, initials: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(28.dp)
            )
        }

        Spacer(Modifier.width(MindpulseSpacing.lg))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = participantId?.let { stringResource(R.string.profile_header_participant, it) }
                    ?: stringResource(R.string.profile_header_no_participant),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(MindpulseSpacing.xs))
            Text(
                text = initials?.let { stringResource(R.string.profile_header_operator, it) } ?: stringResource(R.string.profile_demo_account),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ProfileRow(
    title: String,
    subtitle: String,
    iconTint: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconResId: Int? = null,
    onClick: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(MindpulseSpacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                icon != null -> Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(MindpulseSizes.metricIcon)
                )

                iconResId != null -> Icon(
                    painter = painterResource(id = iconResId),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(MindpulseSizes.metricIcon)
                )
            }

            Spacer(Modifier.width(MindpulseSpacing.md))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(MindpulseSpacing.xs))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

