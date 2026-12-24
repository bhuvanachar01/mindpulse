package com.mindful.app.core.flow

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThrottleLatestTest {

    @Test
    fun `a thousand updates a second reach the UI at most ten times, ending on the latest`() = runTest {
        val source = flow {
            repeat(1_000) {
                emit(it)
                delay(1)
            }
        }
        val start = currentTime
        val seen = source.throttleLatest(100).toList()
        assertTrue("emitted ${seen.size}", seen.size in 2..11)
        assertEquals(0, seen.first())
        assertEquals(999, seen.last())   // the final state is never lost
        assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
        assertTrue(currentTime - start >= 1_000)
    }

    @Test
    fun `a slow source passes through unchanged`() = runTest {
        val source = flow {
            repeat(5) {
                emit(it)
                delay(500)
            }
        }
        assertEquals(listOf(0, 1, 2, 3, 4), source.throttleLatest(100).toList())
    }
}
