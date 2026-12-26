package jp.nuits.echomuse.audio

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val STREAM_ALIAS = "dlna-stream.invalid"
private val hostLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

internal fun normalizeDlnaHost(input: String): String? {
    val host = input.trim().lowercase()
    if (host.isEmpty() || host.length > 253 || host == STREAM_ALIAS) return null
    val parts = host.split('.')
    if (parts.all { part -> part.all { it in '0'..'9' } }) {
        if (parts.size != 4) return null
        for (part in parts) {
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255 || value.toString() != part) return null
        }
        if (parts.first().toInt() !in 1..223) return null
    } else if (parts.any { !hostLabel.matches(it) } || parts.last().none { it in 'a'..'z' }) {
        return null
    }
    return host
}

/** Bind each request, including later range reads, to the settings at track start. */
internal class DlnaStream private constructor(val url: HttpUrl) {
    companion object {
        private val client = OkHttpClient.Builder()
            .followRedirects(false)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        fun from(uri: String, allowedHost: String?): DlnaStream? {
            if (!uri.startsWith("http://", true) && !uri.startsWith("https://", true)) return null
            val url = uri.toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.host == STREAM_ALIAS) return null
            if (!url.isHttps && url.host != allowedHost?.let(::normalizeDlnaHost)) return null
            return DlnaStream(url)
        }
    }

    // Android's cleartext exceptions are static. The alias is local to this client:
    // no system DNS lookup for it, no proxies, no redirects and no changes to TLS.
    private val transport by lazy {
        if (url.isHttps) client else client.newBuilder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != STREAM_ALIAS) throw UnknownHostException(hostname)
                    return Dns.SYSTEM.lookup(url.host)
                }
            })
            .build()
    }

    fun newCall(position: Long): okhttp3.Call {
        val request = Request.Builder()
        if (url.isHttps) {
            request.url(url)
        } else {
            request.url(url.newBuilder().host(STREAM_ALIAS).build())
            request.header("Host", if (url.port == 80) url.host else "${url.host}:${url.port}")
        }
        if (position > 0) request.header("Range", "bytes=$position-")
        return transport.newCall(request.build())
    }
}
