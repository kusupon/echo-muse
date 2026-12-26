package jp.nuits.echomuse.home

import jp.nuits.echomuse.audio.normalizeDlnaHost
import org.json.JSONObject

internal data class DlnaDiscovery(val address: String? = null, val permissionDenied: Boolean = false)

// The HA URL may point at a reverse proxy. Use only an unambiguous, private IPv4
// address from the active default adapter, never an address offered by a DLNA sender.
internal fun discoverDlnaAddress(network: JSONObject): String? {
    val adapters = network.optJSONArray("adapters") ?: return null
    var selected: String? = null
    for (i in 0 until adapters.length()) {
        val adapter = adapters.optJSONObject(i) ?: continue
        if (!adapter.optBoolean("enabled") || !adapter.optBoolean("default")) continue
        val addresses = adapter.optJSONArray("ipv4") ?: continue
        for (j in 0 until addresses.length()) {
            val raw = addresses.optJSONObject(j)?.optString("address") ?: continue
            val ip = normalizeDlnaHost(raw) ?: continue
            val parts = ip.split('.')
            if (parts.size != 4 || parts.any { it.toIntOrNull() == null }) continue
            if (parts[0] != "10" && !ip.startsWith("192.168.") &&
                !(parts[0] == "172" && parts[1].toInt() in 16..31)) continue
            if (selected != null && selected != ip) return null
            selected = ip
        }
    }
    return selected
}
