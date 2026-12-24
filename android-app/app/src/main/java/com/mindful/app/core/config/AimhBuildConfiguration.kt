package com.mindful.app.core.config

import com.mindful.app.BuildConfig

object AimhBuildConfiguration {
    const val APP_NAME: String = "AIMH"
    const val LOG_TAG: String = "AIMH"

    val applicationId: String
        get() = BuildConfig.APPLICATION_ID

    val versionCode: Int
        get() = BuildConfig.VERSION_CODE

    val versionName: String
        get() = BuildConfig.VERSION_NAME

    val isDebugBuild: Boolean
        get() = BuildConfig.DEBUG
}
