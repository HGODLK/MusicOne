package com.musicone.source.runtime

import androidx.compose.runtime.Composable
import com.musicone.source.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceBirthdayLeaseTest {
    private open class Entry(kind: SourceKind = SourceKind.MAIN) : SourceEntry {
        override val descriptor = SourceDescriptor("org.example.birthday", "生日测试", kind, 1, "1", emptySet())
        override val implementedCapabilities = emptySet<SourceCapability>()
        override fun initialize(environment: SourceEnvironment) {}
        override fun close() {}
        @Composable override fun Content(route: SourceRoute) {}
    }
    private fun guarded(lease: SourceOperationLease, read: suspend () -> SourceBirthday?) =
        SourceGuardedEntry(object : Entry(), SourceAccountBirthdayProvider {
            override suspend fun birthday() = read()
        }, lease) as SourceAccountBirthdayProvider

    @Test fun onlySupportingSourcesExposeBirthday() = runBlocking {
        val lease = SourceOperationLease {}
        assertFalse(SourceGuardedEntry(Entry(), lease) is SourceAccountBirthdayProvider)
        val expected = SourceBirthday(null, 2, 29)
        assertEquals(expected, guarded(lease) { expected }.birthday())
        assertNull(guarded(lease) { null }.birthday())
    }

    @Test fun accountSwitchRejectsLateBirthday() = runBlocking {
        var account = 1
        val lease = SourceOperationLease {}.apply { accountVersion = { account } }
        val provider = guarded(lease) { account++; SourceBirthday(null, 1, 1) }
        assertTrue(runCatching { provider.birthday() }.exceptionOrNull() is CancellationException)
    }

    @Test fun removalCancelsPendingBirthday() = runBlocking {
        val lease = SourceOperationLease {}
        val provider = guarded(lease) { awaitCancellation() }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { provider.birthday() }
        lease.close()
        pending.join()
        assertTrue(pending.isCancelled)
    }
}
