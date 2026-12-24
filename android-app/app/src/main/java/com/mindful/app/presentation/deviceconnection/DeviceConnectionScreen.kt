package com.mindful.app.presentation.deviceconnection

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.core.permission.BlePermissions
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.presentation.components.LoadingState
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing
import com.mindful.app.presentation.theme.MindpulseTheme

/**
 * The sensor link: connect, stream, record, mark protocol phases, export, and
 * diagnostics. The live signals themselves are on the Live screen.
 */
@Composable
fun DeviceConnectionScreen(
    onNavigateBack: () -> Unit,
    onOpenLive: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DeviceConnectionViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    // BLE needs runtime permissions; ask only when the user scans for the real device.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.onScan() }   // the repository reports a still-missing permission itself

    // Android 13+: the recording notification needs permission. Recording starts either way;
    // without it the keep-alive still runs, only its notification is hidden.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.onStartRecording() }
    var pendingAutoTask by remember { mutableStateOf<String?>(null) }
    val autoNotificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { pendingAutoTask?.let(viewModel::onStartAutoProtocol); pendingAutoTask = null }

    val actions = SensorLinkActions(
        onSelectSource = viewModel::onSelectSource,
        onScan = {
            val link = (uiState as? DeviceConnectionUiState.Content)?.link
            if (link?.source == SensorSourceKind.BLE_DEVICE && !BlePermissions.granted(context)) {
                permissionLauncher.launch(BlePermissions.required())
            } else {
                viewModel.onScan()
            }
        },
        onStopScan = viewModel::onStopScan,
        onConnect = viewModel::onConnect,
        onDisconnect = viewModel::onDisconnect,
        onCommands = { commands -> viewModel.onCommands(*commands) },
        onStartRecording = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.onStartRecording()
            }
        },
        onStopRecording = viewModel::onStopRecording,
        onMarkPhase = viewModel::onMarkPhase,
        onExportRecording = viewModel::onExportRecording,
        onUploadRecording = viewModel::onUploadRecording,
        onStartAutoProtocol = { task ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                pendingAutoTask = task
                autoNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.onStartAutoProtocol(task)
            }
        },
        onCancelAutoProtocol = viewModel::onCancelAutoProtocol,
        onDeleteRecording = viewModel::onDeleteRecording,
        onSetParticipant = viewModel::onSetParticipant,
        onOpenLive = onOpenLive
    )

    DeviceConnectionScreen(
        uiState = uiState,
        actions = actions,
        onNavigateBack = onNavigateBack,
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceConnectionScreen(
    uiState: DeviceConnectionUiState,
    actions: SensorLinkActions,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(text = stringResource(R.string.destination_device_connection)) },
            navigationIcon = {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.device_connection_back)
                    )
                }
            }
        )

        when (uiState) {
            DeviceConnectionUiState.Loading -> LoadingState()
            is DeviceConnectionUiState.Content -> DeviceConnectionContent(
                link = uiState.link,
                actions = actions
            )
        }
    }
}

@Composable
private fun DeviceConnectionContent(
    link: SensorLinkUiModel,
    actions: SensorLinkActions,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.sm))

        Text(
            text = stringResource(R.string.device_connection_ble_notice_message),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        SensorLinkSection(link = link, actions = actions)

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.device_connection_hardware_section),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        hardwareItemResIds.forEachIndexed { index, itemResId ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
            Text(
                text = stringResource(itemResId),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = MindpulseSpacing.md)
            )
        }

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

private val hardwareItemResIds = listOf(
    R.string.device_connection_hardware_esp32,
    R.string.device_connection_hardware_ads1292r,
    R.string.device_connection_hardware_ads1115,
    R.string.device_connection_hardware_gsr,
    R.string.device_connection_hardware_electrodes,
    R.string.device_connection_hardware_power
)
