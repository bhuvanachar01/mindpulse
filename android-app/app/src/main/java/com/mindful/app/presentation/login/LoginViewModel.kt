package com.mindful.app.presentation.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.R
import com.mindful.app.domain.model.SignInResult
import com.mindful.app.domain.usecase.SignInUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Holds the login form and delegates the attempt to the sign-in use case.
 *
 * No credential handling lives in the screen, and none lives here either: the
 * decision belongs to the repository behind the use case.
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val signIn: SignInUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    fun onEmailChange(value: String) {
        _uiState.update { it.copy(email = value, errorMessageResId = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, errorMessageResId = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    fun onRememberMeChange(value: Boolean) {
        _uiState.update { it.copy(rememberMe = value) }
    }

    fun onSubmit() {
        if (_uiState.value.isSubmitting) return
        _uiState.update { it.copy(isSubmitting = true, errorMessageResId = null) }

        viewModelScope.launch {
            val current = _uiState.value
            when (signIn(email = current.email, password = current.password)) {
                is SignInResult.Success ->
                    _uiState.update { it.copy(isSubmitting = false, isSignedIn = true) }

                SignInResult.MissingEmail ->
                    _uiState.update {
                        it.copy(isSubmitting = false, errorMessageResId = R.string.login_error_email)
                    }

                SignInResult.MissingPassword ->
                    _uiState.update {
                        it.copy(isSubmitting = false, errorMessageResId = R.string.login_error_password)
                    }
            }
        }
    }

    fun onSignedInHandled() {
        _uiState.update { it.copy(isSignedIn = false) }
    }
}
