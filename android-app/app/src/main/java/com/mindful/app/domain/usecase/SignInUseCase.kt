package com.mindful.app.domain.usecase

import com.mindful.app.domain.model.SignInResult
import com.mindful.app.domain.repository.AuthRepository
import javax.inject.Inject

class SignInUseCase @Inject constructor(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(email: String, password: String): SignInResult =
        authRepository.signIn(email = email, password = password)
}
