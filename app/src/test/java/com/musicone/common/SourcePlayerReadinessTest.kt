package com.musicone
import com.musicone.playerpage.*

import androidx.compose.runtime.BroadcastFrameClock
import com.musicone.sourceintegration.SourcePlayerLayoutReadiness
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SourcePlayerReadinessTest {
    @Test fun retainedPageIsAskedToReportAgainOnEveryOpening() {
        val readiness = SourcePlayerLayoutReadiness()
        readiness.markReady()
        val round = readiness.round
        readiness.reset()
        assertFalse(readiness.reported)
        assertEquals(round + 1, readiness.round)
    }

    @Test fun closingBeforePackageLayoutCancelsPendingPreparation() = runBlocking {
        val readiness = SourcePlayerLayoutReadiness()
        val task = async { readiness.awaitReady(emptySet(), { fail(it) }) }
        yield()
        assertFalse(task.isCompleted)
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
    }

    @Test fun failurePageCanOpenWithoutTheBrokenPackagesSharedTargets() = runBlocking {
        val readiness = SourcePlayerLayoutReadiness()
        readiness.markFailed()
        readiness.markReady()
        readiness.awaitReady(setOf(PlayerSharedElement.ARTWORK), { fail(it) })
    }

    @Test fun openingAgainDoesNotReusePreviousPagesTargets() = runBlocking(BroadcastFrameClock()) {
        val readiness = SourcePlayerLayoutReadiness()
        readiness.publish(PlayerSharedElement.TITLE, Any())
        readiness.markReady()
        readiness.awaitReady(setOf(PlayerSharedElement.TITLE), { fail(it) })
        readiness.reset()
        readiness.markReady()
        var failure: String? = null
        readiness.awaitReady(setOf(PlayerSharedElement.TITLE), { failure = it })
        assertTrue(failure.orEmpty().contains("TITLE"))
    }

    @Test fun declaredSharedTargetStillRequiresAHostSource() = runBlocking(BroadcastFrameClock()) {
        val readiness = SourcePlayerLayoutReadiness()
        readiness.publish(PlayerSharedElement.ARTWORK, Any())
        readiness.markReady()
        var failure: String? = null
        readiness.awaitReady(setOf(PlayerSharedElement.ARTWORK), { failure = it }, sourceReady = { false })
        assertTrue(failure.orEmpty().contains("ARTWORK"))
    }
}
