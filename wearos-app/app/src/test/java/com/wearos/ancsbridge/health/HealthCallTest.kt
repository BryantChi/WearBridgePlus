package com.wearos.ancsbridge.health

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HealthCallTest {

    private suspend fun expectUnavailable(block: suspend () -> Unit) {
        try {
            healthCall(block)
            fail("should have been reported as unavailable")
        } catch (_: HealthUnavailableException) {
        }
    }

    /** 手錶沒有 Health Services 時，函式庫丟的是 CancellationException；照單全收的話協程會無聲結束。 */
    @Test
    fun `a missing health service is an error, not a cancelled coroutine`() = runTest {
        expectUnavailable { throw CancellationException("Service not available") }
        expectUnavailable { throw SecurityException("permission revoked") }
    }

    @Test
    fun `a service that never answers does not hang the app`() = runTest {
        expectUnavailable { awaitCancellation() }
    }

    @Test
    fun `leaving the screen still cancels normally`() = runTest {
        var reportedAsError = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                healthCall { awaitCancellation() }
            } catch (_: HealthUnavailableException) {
                reportedAsError = true
            }
        }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(reportedAsError)
        assertEquals(7, healthCall { 7 })
    }
}
