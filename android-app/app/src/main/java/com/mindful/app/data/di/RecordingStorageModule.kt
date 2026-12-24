package com.mindful.app.data.di

import android.content.Context
import com.mindful.app.data.recording.KeepAliveController
import com.mindful.app.data.recording.RecordingKeepAlive
import com.mindful.app.data.recording.RecordingPersistence
import com.mindful.app.data.recording.ServiceKeepAliveController
import com.mindful.app.data.recording.store.RecordingCatalog
import com.mindful.app.data.recording.store.RecordingStorageLocations
import com.mindful.app.data.recording.store.RecordingStore
import com.mindful.app.data.recording.store.SqliteRecordingCatalog
import com.mindful.app.domain.repository.RecordingArchiveRepository
import com.mindful.app.domain.repository.RecordingBackgroundStatus
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RecordingStorageModule {
    @Binds
    @Singleton
    abstract fun bindRecordingPersistence(impl: RecordingStore): RecordingPersistence

    @Binds
    @Singleton
    abstract fun bindRecordingArchiveRepository(impl: RecordingStore): RecordingArchiveRepository

    @Binds
    @Singleton
    abstract fun bindRecordingCatalog(impl: SqliteRecordingCatalog): RecordingCatalog

    @Binds
    @Singleton
    abstract fun bindKeepAliveController(impl: ServiceKeepAliveController): KeepAliveController

    @Binds
    @Singleton
    abstract fun bindRecordingBackgroundStatus(impl: RecordingKeepAlive): RecordingBackgroundStatus

    companion object {
        /**
         * Journals stay in private app storage. Exports go to the app's own
         * external files directory, which `adb pull` can read without extra permissions.
         */
        @Provides
        @Singleton
        fun provideRecordingStorageLocations(@ApplicationContext context: Context): RecordingStorageLocations =
            RecordingStorageLocations(
                journals = File(context.filesDir, "recordings"),
                exports = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports")
            )
    }
}
