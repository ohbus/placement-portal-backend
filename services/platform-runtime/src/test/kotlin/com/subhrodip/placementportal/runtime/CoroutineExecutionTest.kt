package com.subhrodip.placementportal.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoroutineExecutionTest {
    @Test
    fun cancellationCleansUpChildWork() = runTest {
        var cleaned = false
        val child = launch {
            try {
                awaitCancellation()
            } finally {
                cleaned = true
            }
        }

        runCurrent()
        child.cancelAndJoin()

        assertTrue(cleaned)
    }

    @Test
    fun timeoutCancelsTheOperation() = runTest {
        var timedOut = false
        try {
            withTimeout(1) {
                delay(Long.MAX_VALUE)
            }
        } catch (_: TimeoutCancellationException) {
            timedOut = true
        }
        assertTrue(timedOut)
    }

    @Test
    fun childFailurePropagatesThroughStructuredScope() = runTest {
        var error: IllegalStateException? = null
        try {
            coroutineScope {
                launch { throw IllegalStateException("downstream failed") }.join()
            }
        } catch (failure: IllegalStateException) {
            error = failure
        }

        assertEquals("downstream failed", error?.message)
    }

    @Test
    fun blockingWorkLeavesTheRequestDispatcher() = runTest {
        val requestThread = Thread.currentThread()
        val blockingThread = withContext(Dispatchers.IO) {
            Thread.currentThread()
        }

        assertNotEquals(requestThread, blockingThread)
    }
}
