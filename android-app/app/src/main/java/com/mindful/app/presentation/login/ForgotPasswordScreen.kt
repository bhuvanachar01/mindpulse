package com.mindful.app.presentation.login

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.mindful.app.R
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * The password reset request screen.
 *
 * This is presentation only: nothing is sent and no reset is performed. The
 * real flow belongs to the future authentication phase.
 */
@Composable
fun ForgotPasswordScreen(
    onBackToSignIn: () -> Unit,
    modifier: Modifier = Modifier
) {
    var email by rememberSaveable { mutableStateOf("") }

    AuthScaffold(
        title = stringResource(R.string.forgot_title),
        subtitle = stringResource(R.string.forgot_subtitle),
        modifier = modifier
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                modifier = Modifier.authField(),
                label = { Text(stringResource(R.string.login_email_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done
                ),
                shape = MaterialTheme.shapes.medium
            )

            Spacer(Modifier.height(MindpulseSpacing.lg))

            Button(
                onClick = { },
                enabled = false,
                modifier = Modifier.authField().height(MindpulseSizes.buttonHeight),
                shape = MaterialTheme.shapes.medium
            ) {
                Text(
                    text = stringResource(R.string.forgot_send_reset_link),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(Modifier.height(MindpulseSpacing.sm))

            TextButton(onClick = onBackToSignIn) {
                Text(
                    text = stringResource(R.string.forgot_back_to_sign_in),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(Modifier.height(MindpulseSpacing.lg))

            Text(
                text = stringResource(R.string.forgot_demo_notice),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.authField()
            )
        }
    }
}
