package dev.paddock.ssh

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * A computer on the same network. [hosts] are the ways to find it, its name first: an address can
 * change from day to day. Whatever answers must have [hostKey], the SHA-256 of its public key.
 */
data class SshAddress(val user: String, val hosts: List<String>, val port: Int, val hostKey: String) {
    /** The name to show, without the `.local` every computer has. */
    val name: String get() = hosts.first().removeSuffix(".local")

    override fun toString(): String =
        "ssh://${encode(user)}@${hosts.first()}:$port?key=$hostKey" + hosts.drop(1).joinToString("") { "&ip=${encode(it)}" }

    companion object {
        fun parse(text: String): SshAddress? {
            val uri = uri(text) ?: return null
            if (uri.scheme != "ssh") return null
            val query = query(uri)
            return SshAddress(
                uri.userInfo ?: return null, listOf(uri.host ?: return null) + query["ip"].orEmpty(),
                uri.port.takeIf { it > 0 } ?: 22, query["key"]?.firstOrNull() ?: return null,
            )
        }
    }
}

/** What `scripts/pair.sh` shows: where the computer is, and a key that is good for one pairing. */
class PairingCode(val address: SshAddress, internal val key: EcKey) {
    companion object {
        fun parse(text: String): PairingCode? {
            val uri = uri(text.trim()) ?: return null
            if (uri.scheme != "paddock" || uri.host != "pair") return null
            val query = query(uri)
            val hosts = query["h"].orEmpty().ifEmpty { return null }
            val address = SshAddress(
                query["u"]?.firstOrNull() ?: return null, hosts,
                query["p"]?.firstOrNull()?.toIntOrNull() ?: 22, query["k"]?.firstOrNull() ?: return null,
            )
            val key = query["i"]?.firstOrNull()?.let { runCatching { EcKey.fromBytes(Base64.getUrlDecoder().decode(it)) }.getOrNull() }
            return PairingCode(address, key ?: return null)
        }
    }
}

private fun uri(text: String): URI? = runCatching { URI(text) }.getOrNull()

private fun query(uri: URI): Map<String, List<String>> = uri.rawQuery.orEmpty().split('&').filter { '=' in it }
    .groupBy({ it.substringBefore('=') }, { URLDecoder.decode(it.substringAfter('='), "UTF-8") })

private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
