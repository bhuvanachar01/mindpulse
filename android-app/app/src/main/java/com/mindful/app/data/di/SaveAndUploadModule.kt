package com.mindful.app.data.di

import com.mindful.app.data.cloud.FirestoreRecordingUploader
import com.mindful.app.data.recording.AutoProtocolController
import com.mindful.app.data.recording.export.CloudRecordingUploader
import com.mindful.app.data.recording.export.DefaultSavedRecordingPublisher
import com.mindful.app.data.recording.export.MediaStorePhoneCsvSaver
import com.mindful.app.data.recording.export.PhoneCsvSaver
import com.mindful.app.domain.repository.AutoProtocolRepository
import com.mindful.app.domain.repository.SavedRecordingPublisher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SaveAndUploadModule {
    @Binds
    @Singleton
    abstract fun bindPhoneCsvSaver(impl: MediaStorePhoneCsvSaver): PhoneCsvSaver

    @Binds
    @Singleton
    abstract fun bindCloudRecordingUploader(impl: FirestoreRecordingUploader): CloudRecordingUploader

    @Binds
    @Singleton
    abstract fun bindSavedRecordingPublisher(impl: DefaultSavedRecordingPublisher): SavedRecordingPublisher

    @Binds
    @Singleton
    abstract fun bindAutoProtocolRepository(impl: AutoProtocolController): AutoProtocolRepository
}
