package com.mindful.app.data.di

import com.mindful.app.data.inference.AssetEcgAnalyzerProvider
import com.mindful.app.data.inference.EcgAnalyzerProvider
import com.mindful.app.data.inference.LiveEcgAnalyzer
import com.mindful.app.data.inference.RecordingEcgAnalyzer
import com.mindful.app.domain.repository.LiveAnalysisRepository
import com.mindful.app.domain.repository.RecordingAnalysisRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AnalysisModule {
    @Binds
    @Singleton
    abstract fun bindEcgAnalyzerProvider(provider: AssetEcgAnalyzerProvider): EcgAnalyzerProvider

    @Binds
    @Singleton
    abstract fun bindLiveAnalysis(analyzer: LiveEcgAnalyzer): LiveAnalysisRepository

    @Binds
    @Singleton
    abstract fun bindRecordingAnalysis(analyzer: RecordingEcgAnalyzer): RecordingAnalysisRepository
}
