package com.mindful.app.domain.model

/**
 * How the credentials were obtained.
 *
 * Every sign-in in the current application is a demonstration sign-in. The
 * value exists so a screen can never present a demo session as a real one.
 */
enum class AuthOrigin {
    DEMONSTRATION
}

/**
 * The result of attempting to sign in.
 */
sealed interface SignInResult {

    /** The credentials were accepted. */
    data class Success(val origin: AuthOrigin) : SignInResult

    /** The email field was not filled in. */
    data object MissingEmail : SignInResult

    /** The password field was not filled in. */
    data object MissingPassword : SignInResult
}
