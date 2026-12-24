package com.mindful.app.presentation.login

import androidx.annotation.StringRes

/**
 * Everything the login screen renders.
 */
data class LoginUiState(
    val email: String = "",
    val password: String = "",
    val isPasswordVisible: Boolean = false,
    val rememberMe: Boolean = false,
    val isSubmitting: Boolean = false,
    @StringRes val errorMessageResId: Int? = null,
    val isSignedIn: Boolean = false
) {
    val canSubmit: Boolean
        get() = !isSubmitting
}
