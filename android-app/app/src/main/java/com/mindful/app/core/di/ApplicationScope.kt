package com.mindful.app.core.di

import javax.inject.Qualifier

/**
 * A coroutine scope that lives as long as the application, for work that must
 * outlive any one screen, such as the device link.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
