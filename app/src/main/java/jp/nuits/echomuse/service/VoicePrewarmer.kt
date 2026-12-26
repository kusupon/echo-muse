package jp.nuits.echomuse.service

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class CachedVmTarget(
    val ownerKey: String,
    val vmId: String,
    val vmAuthToken: String,
    val noiseHost: String,
    val apiRoot: String,
    val cachedAtElapsedMs: Long = SystemClock.elapsedRealtime(),
)

/** Owns only idle transports. A call takes exclusive ownership via take(). */
internal class VoicePrewarmer<L : VoicePrewarmer.Link>(
    private val scope: CoroutineScope,
    private val canWarm: (String, String) -> Boolean,
    private val refreshTarget: suspend (String, String) -> CachedVmTarget?,
    private val connect: (CachedVmTarget) -> L?,
) {
    interface Link {
        val target: CachedVmTarget
        val job: Job
        val isOpen: Boolean
        val createdAtElapsedMs: Long
        suspend fun awaitReady()
        fun close()
    }

    companion object {
        const val MAX_AGE_MS = 25 * 60_000L
        private const val REFRESH_MS = 20 * 60_000L
        private const val RETRY_MS = 5_000L
    }

    @Volatile
    var cachedTarget: CachedVmTarget? = null
        private set

    private var worker: Job? = null
    private var ready: L? = null

    @Synchronized
    fun cache(target: CachedVmTarget) {
        val previous = cachedTarget
        if (previous?.ownerKey != target.ownerKey || previous.vmId != target.vmId) {
            clear(clearVmCache = true)
        }
        cachedTarget = target
    }

    @Synchronized
    fun clear(clearVmCache: Boolean) {
        stopWorker()
        ready?.close()
        ready = null
        if (clearVmCache) cachedTarget = null
    }

    private fun stopWorker() {
        worker?.cancel()
        worker = null
    }

    @Synchronized
    fun take(ownerKey: String): L? {
        stopWorker()
        val link = idleLink() ?: return null
        ready = null
        if (link.target.ownerKey == ownerKey) return link
        link.close()
        return null
    }

    @Synchronized
    fun ensure(ownerKey: String, vmId: String, delayMs: Long = 0L) {
        if (worker?.isActive == true || !canWarm(ownerKey, vmId)) return
        worker = scope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            var retryMs = RETRY_MS
            while (isActive && canWarm(ownerKey, vmId)) {
                val current = idleLink()
                if (current != null) {
                    val remaining = current.createdAtElapsedMs + REFRESH_MS - SystemClock.elapsedRealtime()
                    if (remaining > 0) {
                        val closed = withTimeoutOrNull(remaining) { current.job.join() } != null
                        if (SystemClock.elapsedRealtime() - current.createdAtElapsedMs >= 15_000L) {
                            retryMs = RETRY_MS
                        }
                        if (closed) {
                            delay(retryMs)
                            retryMs = (retryMs * 2).coerceAtMost(60_000L)
                        }
                        continue
                    }
                }
                if (!replace(ownerKey, vmId)) {
                    val expiresIn = current?.let {
                        it.createdAtElapsedMs + MAX_AGE_MS - SystemClock.elapsedRealtime()
                    }
                    delay(minOf(retryMs, expiresIn ?: retryMs))
                    retryMs = (retryMs * 2).coerceAtMost(60_000L)
                }
            }
        }
        worker?.start()
    }

    @Synchronized
    private fun idleLink(): L? {
        val link = ready ?: return null
        if (link.job.isActive && link.isOpen &&
            SystemClock.elapsedRealtime() - link.createdAtElapsedMs < MAX_AGE_MS
        ) return link
        ready = null
        link.close()
        return null
    }

    private suspend fun replace(ownerKey: String, vmId: String): Boolean {
        val context = currentCoroutineContext()
        var pending: L? = null
        try {
            val cached = cachedTarget
            val target = cached?.takeIf {
                it.ownerKey == ownerKey && it.vmId == vmId &&
                    SystemClock.elapsedRealtime() - it.cachedAtElapsedMs < REFRESH_MS
            } ?: refreshTarget(ownerKey, vmId) ?: return false
            context.ensureActive()
            if (!canWarm(ownerKey, vmId)) return false
            val candidate = connect(target) ?: return false
            pending = candidate
            candidate.awaitReady()
            // take() and clear() can cancel this worker during the handshake. Never
            // publish a late result or close a transport already handed to a call.
            val previous = synchronized(this) {
                if (worker !== context.job || !context.isActive || !canWarm(ownerKey, vmId) ||
                    cachedTarget !== cached || !candidate.job.isActive || !candidate.isOpen
                ) return false
                val old = ready
                cachedTarget = target
                ready = candidate
                pending = null
                old
            }
            previous?.close()
            return true
        } catch (e: Exception) {
            context.ensureActive()
            Log.w("VoicePrewarmer", "Voice prewarm failed: ${e.javaClass.simpleName}")
            return false
        } finally {
            pending?.close()
        }
    }
}
