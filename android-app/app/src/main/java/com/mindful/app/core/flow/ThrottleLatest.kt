package com.mindful.app.core.flow

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/**
 * At most one value per [periodMillis], always ending on the latest value.
 *
 * For UI state only: intermediate values are skipped by design. Never use it on
 * a data path that must keep every sample (see SensorRecorder).
 */
fun <T> Flow<T>.throttleLatest(periodMillis: Long): Flow<T> {
    require(periodMillis > 0)
    return conflate().transform {
        emit(it)
        delay(periodMillis)
    }
}
