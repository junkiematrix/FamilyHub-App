package com.familyhub.app.di

import android.content.Context
import com.familyhub.app.data.local.AppPreferences
import com.familyhub.app.repository.AppUpdateRepository
import com.familyhub.app.repository.FallDetectionRepository
import com.familyhub.app.repository.LocationRepository
import com.familyhub.app.repository.TelemetryRepository
import com.familyhub.app.repository.WeatherRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideAppPreferences(@ApplicationContext context: Context): AppPreferences =
        AppPreferences(context)

    @Provides
    @Singleton
    fun provideLocationRepository(
        @ApplicationContext context: Context,
        prefs: AppPreferences
    ): LocationRepository = LocationRepository(context, prefs)

    @Provides
    @Singleton
    fun provideTelemetryRepository(
        @ApplicationContext context: Context
    ): TelemetryRepository = TelemetryRepository(context)

    @Provides
    @Singleton
    fun provideWeatherRepository(): WeatherRepository = WeatherRepository()

    @Provides
    @Singleton
    fun provideFallDetectionRepository(
        @ApplicationContext context: Context
    ): FallDetectionRepository = FallDetectionRepository(context)

    @Provides
    @Singleton
    fun provideAppUpdateRepository(
        @ApplicationContext context: Context
    ): AppUpdateRepository = AppUpdateRepository(context)
}
