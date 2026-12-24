package com.mindful.app.presentation.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * The Mindpulse sign-in screen.
 */
@Composable
fun LoginScreen(
    onSignedIn: () -> Unit,
    onForgotPassword: () -> Unit,
    onSignUp: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(uiState.isSignedIn) {
        if (uiState.isSignedIn) {
            viewModel.onSignedInHandled()
            onSignedIn()
        }
    }

    LoginScreen(
        uiState = uiState,
        onForgotPassword = onForgotPassword,
        onSignUp = onSignUp,
        onEmailChange = viewModel::onEmailChange,
        onPasswordChange = viewModel::onPasswordChange,
        onTogglePasswordVisibility = viewModel::onTogglePasswordVisibility,
        onRememberMeChange = viewModel::onRememberMeChange,
        onSubmit = viewModel::onSubmit,
        modifier = modifier
    )
}

@Composable
private fun LoginScreen(
    uiState: LoginUiState,
    onForgotPassword: () -> Unit,
    onSignUp: () -> Unit,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onRememberMeChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fieldModifier = Modifier
        .fillMaxWidth()
        .widthIn(max = MAX_FORM_WIDTH)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = MindpulseSpacing.screenHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(MindpulseSpacing.sectionGap * 2))

        Icon(
            painter = painterResource(id = R.drawable.aimh_logo),
            contentDescription = stringResource(R.string.brand_logo_description),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(MindpulseSizes.brandMarkLarge)
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        Text(
            text = stringResource(R.string.brand_name),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.login_welcome_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.sm))

        Text(
            text = stringResource(R.string.login_welcome_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))

        OutlinedTextField(
            value = uiState.email,
            onValueChange = onEmailChange,
            modifier = fieldModifier,
            label = { Text(stringResource(R.string.login_email_label)) },
            singleLine = true,
            enabled = !uiState.isSubmitting,
            isError = uiState.errorMessageResId == R.string.login_error_email,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next
            ),
            shape = MaterialTheme.shapes.medium
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        OutlinedTextField(
            value = uiState.password,
            onValueChange = onPasswordChange,
            modifier = fieldModifier,
            label = { Text(stringResource(R.string.login_password_label)) },
            singleLine = true,
            enabled = !uiState.isSubmitting,
            isError = uiState.errorMessageResId == R.string.login_error_password,
            visualTransformation = if (uiState.isPasswordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            trailingIcon = {
                IconButton(onClick = onTogglePasswordVisibility) {
                    Icon(
                        painter = painterResource(
                            id = if (uiState.isPasswordVisible) {
                                R.drawable.ic_password_hidden
                            } else {
                                R.drawable.ic_password_visible
                            }
                        ),
                        contentDescription = stringResource(
                            if (uiState.isPasswordVisible) {
                                R.string.login_hide_password
                            } else {
                                R.string.login_show_password
                            }
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            shape = MaterialTheme.shapes.medium
        )

        Spacer(Modifier.height(MindpulseSpacing.xs))

        Row(
            modifier = fieldModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = uiState.rememberMe,
                    onCheckedChange = onRememberMeChange,
                    enabled = !uiState.isSubmitting
                )
                Text(
                    text = stringResource(R.string.login_remember_me),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onForgotPassword) {
                Text(
                    text = stringResource(R.string.login_forgot_password),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }

        if (uiState.errorMessageResId != null) {
            Spacer(Modifier.height(MindpulseSpacing.sm))
            Text(
                text = stringResource(uiState.errorMessageResId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = fieldModifier
            )
        }

        Spacer(Modifier.height(MindpulseSpacing.lg))

        Button(
            onClick = onSubmit,
            enabled = uiState.canSubmit,
            modifier = fieldModifier.height(MindpulseSizes.buttonHeight),
            shape = MaterialTheme.shapes.medium
        ) {
            if (uiState.isSubmitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text(
                    text = stringResource(R.string.login_sign_in),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.lg))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.login_no_account),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onSignUp) {
                Text(
                    text = stringResource(R.string.login_sign_up),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.md))

        Text(
            text = stringResource(R.string.login_demo_notice),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = fieldModifier
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

private val MAX_FORM_WIDTH = 480.dp
