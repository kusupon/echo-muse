package jp.nuits.echomuse.service

import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class VoicePrewarmerTest {
    private class FakeLink(
        override val target: CachedVmTarget,
        private val handshake: CompletableDeferred<Unit>,
    ) : VoicePrewarmer.Link {
        override val createdAtElapsedMs = android.os.SystemClock.elapsedRealtime()
        override val job = Job()
        override val isOpen get() = handshake.isCompleted && job.isActive
        override suspend fun awaitReady() = handshake.await()
        override fun close() = job.cancel()
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
    private val links = mutableListOf<FakeLink>()
    private var handshake = CompletableDeferred(Unit)
    private var online = true
    private var fetches = 0
    private var fetchFails = false
    private val warmer = VoicePrewarmer(
        scope = scope,
        canWarm = { _, _ -> online },
        refreshTarget = { owner, vm ->
            fetches++
            if (fetchFails) null else CachedVmTarget(owner, vm, "token$fetches", "host", "root")
        },
        connect = { FakeLink(it, handshake).also(links::add) },
    )

    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun start() {
        warmer.cache(CachedVmTarget("owner", "vm", "token0", "host", "root"))
        warmer.ensure("owner", "vm")
        advance(0)
    }

    @After fun cleanup() {
        warmer.clear(clearVmCache = true)
        scope.cancel()
    }

    @Test fun repeatsBeforeExpiryAndDuplicateRequestsDoNotPostponeRenewal() {
        start()
        advance(1199)
        warmer.ensure("owner", "vm")
        assertEquals(1, links.size)
        assertEquals(0, fetches)
        advance(1)
        assertEquals(2, links.size)
        assertFalse(links.first().job.isActive)
        advance(1200)
        assertEquals(3, links.size)
        assertEquals("token2", warmer.cachedTarget?.vmAuthToken)
        assertSame(links.last(), warmer.take("owner"))
        advance(1500)
        assertTrue(links.last().job.isActive)
        assertEquals(3, links.size)
    }

    @Test fun callDuringRefreshKeepsOldSessionAndCancelsOnlyCandidate() {
        start()
        handshake = CompletableDeferred()
        advance(1200)
        assertEquals(2, links.size)
        assertSame(links.first(), warmer.take("owner"))
        handshake.complete(Unit)
        advance(1200)
        assertTrue(links.first().job.isActive)
        assertFalse(links.last().job.isActive)
        assertEquals("token0", warmer.cachedTarget?.vmAuthToken)
        assertNull(warmer.take("owner"))
    }

    @Test fun failedRefreshRetainsOldConnectionAndRetriesWithBackoff() {
        start()
        fetchFails = true
        advance(1205)
        assertEquals(2, fetches)
        assertTrue(links.single().job.isActive)
        fetchFails = false
        advance(9)
        assertEquals(1, links.size)
        advance(1)
        assertFalse(links.first().job.isActive)
        assertSame(links.last(), warmer.take("owner"))
    }

    @Test fun expiredConnectionIsNeverUsedAfterRepeatedFailures() {
        start()
        fetchFails = true
        advance(1500)
        assertFalse(links.single().job.isActive)
        assertNull(warmer.take("owner"))
    }

    @Test fun failedHandshakeClosesCandidateAndKeepsPreviousLink() {
        start()
        handshake = CompletableDeferred<Unit>().apply { completeExceptionally(java.io.IOException()) }
        advance(1200)
        assertEquals(2, links.size)
        assertFalse(links.last().job.isActive)
        assertSame(links.first(), warmer.take("owner"))
        assertTrue(links.first().job.isActive)
    }

    @Test fun switchingOwnersDiscardsBothTheOldConnectionAndPendingRefresh() {
        start()
        handshake = CompletableDeferred()
        advance(1200)
        warmer.cache(CachedVmTarget("new", "vm2", "fresh", "host", "root"))
        handshake.complete(Unit)
        warmer.ensure("new", "vm2")
        advance(0)
        assertEquals(3, links.size)
        assertTrue(links.take(2).none { it.job.isActive })
        assertEquals("fresh", warmer.take("new")?.target?.vmAuthToken)
    }

    @Test fun clearDuringHandshakeStopsBothLinksAndPreventsRepublishing() {
        start()
        handshake = CompletableDeferred()
        advance(1200)
        warmer.clear(clearVmCache = true)
        handshake.complete(Unit)
        advance(1200)
        assertEquals(2, links.size)
        assertTrue(links.none { it.job.isActive })
        assertNull(warmer.cachedTarget)
        assertNull(warmer.take("owner"))
    }

    @Test fun disconnectedControlLinkPausesRefreshUntilRegistration() {
        start()
        online = false
        advance(1200)
        assertEquals(0, fetches)
        online = true
        warmer.ensure("owner", "vm")
        advance(0)
        assertEquals(1, fetches)
        assertSame(links.last(), warmer.take("owner"))
    }

    @Test fun tokenRotationResolvesNewCredentialsAndEarlyDisconnectRewarms() {
        start()
        warmer.clear(clearVmCache = true)
        warmer.ensure("owner", "vm")
        advance(0)
        assertEquals("token1", warmer.cachedTarget?.vmAuthToken)
        links.last().job.complete()
        advance(5)
        assertEquals(3, links.size)
        assertEquals(1, fetches)
        assertSame(links.last(), warmer.take("owner"))
    }
}
