package com.mindful.app.domain.repository

import com.mindful.app.domain.model.SignInResult

/**
 * The application's sign-in contract.
 *
 * The current implementation is a demonstration stand-in. A real
 * authentication implementation replaces it behind this same interface
 * without the use case, view model or screen changing.
 */
interface AuthRepository {
    suspend fun signIn(email: String, password: String): SignInResult
}
