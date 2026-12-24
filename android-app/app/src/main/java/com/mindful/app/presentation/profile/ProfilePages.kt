package com.mindful.app.presentation.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.collectAsState
import com.mindful.app.R
import com.mindful.app.domain.model.StudyIds
import com.mindful.app.presentation.theme.MindpulseSpacing
import java.util.Locale

@Composable
private fun PageScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.page_back))
            }
            Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(MindpulseSpacing.lg))
        content()
        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

@Composable
private fun Heading(text: String) {
    Spacer(Modifier.height(MindpulseSpacing.md))
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
    Spacer(Modifier.height(MindpulseSpacing.xs))
}

@Composable
private fun Body(text: String, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    Spacer(Modifier.height(MindpulseSpacing.xs))
}

/** Participant ID and operator initials kept on this phone; new recordings are tagged with the participant. */
@Composable
fun StudyProfileScreen(onBack: () -> Unit, viewModel: ProfileViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsState()
    var participant by rememberSaveable { mutableStateOf("") }
    var initials by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.profile) {
        if (!loaded) {
            participant = state.profile.participantId ?: ""
            initials = state.profile.operatorInitials ?: ""
            loaded = true
        }
    }
    LaunchedEffect(Unit) { viewModel.clearMessage() }
    val pNorm = StudyIds.normalise(participant)
    val pValid = pNorm.isEmpty() || StudyIds.isParticipantId(pNorm)
    val iNorm = StudyIds.normalise(initials)
    val iValid = iNorm.isEmpty() || StudyIds.isInitials(iNorm)
    PageScaffold(stringResource(R.string.study_profile_title), onBack) {
        Body(stringResource(R.string.study_profile_intro))
        Spacer(Modifier.height(MindpulseSpacing.md))
        OutlinedTextField(
            value = participant, onValueChange = { participant = it.take(12) }, singleLine = true, isError = !pValid,
            label = { Text(stringResource(R.string.study_participant_label)) }, modifier = Modifier.fillMaxWidth()
        )
        Text(stringResource(if (pValid) R.string.study_participant_hint else R.string.study_participant_invalid),
            style = MaterialTheme.typography.bodySmall,
            color = if (pValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(MindpulseSpacing.md))
        OutlinedTextField(
            value = initials, onValueChange = { initials = it.take(4) }, singleLine = true, isError = !iValid,
            label = { Text(stringResource(R.string.study_initials_label)) }, modifier = Modifier.fillMaxWidth()
        )
        Text(stringResource(R.string.study_initials_hint), style = MaterialTheme.typography.bodySmall,
            color = if (iValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(MindpulseSpacing.lg))
        Button(onClick = { viewModel.saveProfile(participant, initials) }, enabled = pValid && iValid, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.study_save))
        }
        state.message?.let {
            Spacer(Modifier.height(MindpulseSpacing.sm))
            Body(it, if (it == "Saved.") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        Heading(stringResource(R.string.study_profile_where_title))
        Body(stringResource(R.string.study_profile_where))
    }
}

/** What the app stores, where, what leaves the phone, and deleting it. */
@Composable
fun PrivacyDataScreen(onBack: () -> Unit, viewModel: ProfileViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.clearMessage() }
    PageScaffold(stringResource(R.string.privacy_title), onBack) {
        Heading(stringResource(R.string.privacy_stored_title))
        Body(stringResource(R.string.privacy_stored_recordings, state.savedRecordings,
            String.format(Locale.getDefault(), "%.1f", state.storedBytes / 1_048_576.0), state.analysedRecordings))
        Body(stringResource(R.string.privacy_stored_profile))
        Body(stringResource(R.string.privacy_stored_exports))
        Heading(stringResource(R.string.privacy_leaves_title))
        Body(stringResource(R.string.privacy_leaves))
        Heading(stringResource(R.string.privacy_ble_title))
        Body(stringResource(R.string.privacy_ble))
        Heading(stringResource(R.string.privacy_delete_title))
        Body(stringResource(R.string.privacy_delete_text))
        Spacer(Modifier.height(MindpulseSpacing.sm))
        Button(
            onClick = { confirm = true },
            enabled = state.savedRecordings > 0,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.privacy_delete_button)) }
        if (state.recordingInProgress) Body(stringResource(R.string.privacy_delete_open), MaterialTheme.colorScheme.error)
        state.message?.let { Body(it, MaterialTheme.colorScheme.primary) }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.privacy_delete_confirm_title)) },
            text = { Text(stringResource(R.string.privacy_delete_confirm_text, state.savedRecordings)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    viewModel.deleteAllRecordings()
                }) { Text(stringResource(R.string.privacy_delete_confirm_button), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.recording_cancel)) } }
        )
    }
}

/** How to use the app for a study session, and how to read its output. */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.help_title), onBack) {
        listOf(
            R.string.help_connect_title to R.string.help_connect,
            R.string.help_record_title to R.string.help_record,
            R.string.help_export_title to R.string.help_export,
            R.string.help_estimate_title to R.string.help_estimate,
            R.string.help_safety_title to R.string.help_safety
        ).forEach { (t, b) ->
            Heading(stringResource(t))
            Body(stringResource(b))
        }
        Spacer(Modifier.height(MindpulseSpacing.md))
        Text(stringResource(R.string.help_readme), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
    }
}
