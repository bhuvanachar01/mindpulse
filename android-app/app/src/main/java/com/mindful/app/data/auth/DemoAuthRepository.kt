package com.mindful.app.data.auth

import com.mindful.app.domain.model.AuthOrigin
import com.mindful.app.domain.model.SignInResult
import com.mindful.app.domain.repository.AuthRepository
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A demonstration sign-in used while the application has no backend.
 *
 * It verifies only that both fields were filled in, then reports success. It
 * does not create an account, contact a server, hash, store or transmit the
 * password, and it keeps no session. The real authentication implementation
 * replaces this class behind [AuthRepository].
 */
@Singleton
class DemoAuthRepository @Inject constructor() : AuthRepository {

    override suspend fun signIn(email: String, password: String): SignInResult {
        if (email.isBlank()) return SignInResult.MissingEmail
        if (password.isBlank()) return SignInResult.MissingPassword

        // A short pause so the button's progress state is visible. No work is done.
        delay(DEMONSTRATION_DELAY_MILLIS)

        return SignInResult.Success(origin = AuthOrigin.DEMONSTRATION)
    }

    private companion object {
        const val DEMONSTRATION_DELAY_MILLIS = 450L
    }
}
