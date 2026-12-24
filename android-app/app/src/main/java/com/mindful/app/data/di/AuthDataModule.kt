package com.mindful.app.data.di

import com.mindful.app.data.auth.DemoAuthRepository
import com.mindful.app.domain.repository.AuthRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthDataModule {
    @Binds
    @Singleton
    abstract fun bindAuthRepository(
        demoAuthRepository: DemoAuthRepository
    ): AuthRepository
}
