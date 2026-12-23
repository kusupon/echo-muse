package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Keep notification audio in memory only for the duration of playback.
internal suspend fun playAnnouncement(audio: ByteArray) = withContext(Dispatchers.Main.immediate) {
    val player = MediaPlayer()
    try {
        player.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        player.setDataSource(object : MediaDataSource() {
            override fun getSize() = audio.size.toLong()
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position < 0 || position >= audio.size) return -1
                val start = position.toInt()
                val count = minOf(size, audio.size - start)
                audio.copyInto(buffer, offset, start, start + count)
                return count
            }
        })
        suspendCancellableCoroutine<Unit> { done ->
            player.setOnPreparedListener {
                if (done.isActive) {
                    try {
                        it.start()
                    } catch (e: IllegalStateException) {
                        done.resumeWithException(e)
                    }
                }
            }
            player.setOnCompletionListener { if (done.isActive) done.resume(Unit) }
            player.setOnErrorListener { _, _, _ ->
                if (done.isActive) done.resumeWithException(IllegalStateException("Audio playback failed"))
                true
            }
            player.prepareAsync()
        }
    } finally {
        player.release()
    }
}
