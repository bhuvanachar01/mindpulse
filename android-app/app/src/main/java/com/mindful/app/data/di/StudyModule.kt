package com.mindful.app.data.di

import com.mindful.app.data.study.PreferencesStudyProfileRepository
import com.mindful.app.domain.repository.StudyProfileRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class StudyModule {
    @Binds
    @Singleton
    abstract fun bindStudyProfile(repository: PreferencesStudyProfileRepository): StudyProfileRepository
}
