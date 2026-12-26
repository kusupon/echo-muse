package jp.nuits.echomuse.home

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import jp.nuits.echomuse.audio.playAnnouncement
import jp.nuits.echomuse.service.EchoMuseRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The service owns the connection. Activities observe only the non-secret snapshot.
internal object HomeAssistant {
    val announcements = HomeAnnouncements({ EchoMuseRuntime.inVoiceConversation }, ::playAnnouncement)
    val client = HomeClient(announcements = announcements, holdLocalSkip = { EchoMuseRuntime.holdLocalSkip(it) })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loading: Job? = null
    private val lock = Mutex()
    private var store: HomeStore? = null

    fun start(context: Context) {
        val storage = HomeStore(context.applicationContext)
        store = storage
        loading = scope.launch {
            lock.withLock {
                try {
                    val saved = withContext(Dispatchers.IO) { storage.load() }
                    if (saved != null) client.start(saved.config, saved.token)
                } catch (e: Exception) {
                    ensureActive()
                    client.stop(Link.STORE_ERROR)
                }
            }
        }
    }

    fun stop() {
        loading?.cancel()
        store = null
        client.stop()
    }

    fun onVoiceCallStarted(pauseLocalDlna: () -> Boolean = { false }) {
        client.pauseForVoiceCall(pauseLocalDlna)
    }

    fun onVoiceCallEnded(resumeLocalDlna: () -> Unit = {}) {
        client.resumeAfterVoiceCall(resumeLocalDlna)
    }

    suspend fun listEntities(address: String, input: String): List<EntityOption> {
        val endpoint = HomeConfig.endpoint(address)
        val token = input.ifBlank {
            lock.withLock {
                val storage = checkNotNull(store)
                withContext(Dispatchers.IO) { storage.savedToken(endpoint) }
            }
        }
        return client.listEntities(endpoint, token)
    }

    // Finish a requested save even if a wake word dismisses the dialog mid-write.
    fun save(config: HomeConfig?, token: String, expected: HomeConfig?, done: (Boolean) -> Unit) {
        val storage = store ?: return done(false)
        scope.launch {
            lock.withLock {
                if (storage !== store || client.state.value.config != expected) {
                    done(false)
                    return@withLock
                }
                val saved = try {
                    withContext(Dispatchers.IO) { storage.save(config, token) }
                } catch (_: Exception) {
                    done(false)
                    return@withLock
                }
                if (store === storage) {
                    if (saved == null) client.stop() else client.start(saved.config, saved.token)
                }
                done(true)
            }
        }
    }

    // Read, modify and encrypt under the same lock as the on-device editor.
    // Only display preferences cross the command boundary.
    suspend fun updateDashboard(checkOwner: () -> Unit, change: (HomeConfig) -> HomeConfig): HomeConfig =
        withContext(Dispatchers.Main.immediate) {
            lock.withLock {
                val storage = checkNotNull(store)
                val current = checkNotNull(client.state.value.config)
                val next = change(current)
                require(next.endpoint == current.endpoint)
                if (current == next) return@withLock current
                val saved = withContext(Dispatchers.IO) {
                    val token = storage.savedToken(current.endpoint)
                    checkOwner()
                    checkNotNull(storage.save(next, token))
                }
                check(store === storage)
                if (next.ids == current.ids) client.updateAppearance(next)
                else client.start(next, saved.token)
                next
            }
        }
}

private class Credentials(val config: HomeConfig, val token: String)

private class HomeStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "home-assistant.bin"))
    private val alias = "echo-muse-home-assistant"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun load(): Credentials? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val json = JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
        return Credentials(HomeConfig.fromJson(json), json.getString("token"))
    }

    fun savedToken(endpoint: String): String {
        val saved = checkNotNull(load())
        check(saved.config.endpoint == endpoint)
        return saved.token
    }

    fun save(config: HomeConfig?, input: String): Credentials? {
        if (config == null) {
            file.delete()
            check(!file.baseFile.exists())
            return null
        }
        val token = input.ifEmpty { savedToken(config.endpoint) }
        val json = config.toJson().put("token", token)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        val encrypted = cipher.doFinal(json.toString().encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        return Credentials(config, token)
    }
}
