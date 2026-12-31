package io.github.nomadcxx.duck

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where a service is and what opens it: an API key, or a password with a user name where one is needed. */
@Serializable
data class Connection(val home: String, val away: String, val key: String, val user: String = "", /** Sent to the away address only. */ val headers: Map<String, String> = emptyMap()) {
    // Never the secrets, wherever this ends up being printed.
    override fun toString() = "Connection"
}

/** Reads "Name: value" lines. */
fun parseHeaders(text: String): Map<String, String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.associate { line ->
    val name = line.substringBefore(':').trim(); val value = line.substringAfter(':', "").trim()
    if (!Regex("[A-Za-z0-9-]+").matches(name) || value.isEmpty() || value.any { it !in ' '..'~' }) throw AddressProblem("Write each header as Name: value.")
    if (name.lowercase() in setOf("host", "cookie", "x-api-key", "content-length", "content-type", "transfer-encoding", "connection")) throw AddressProblem("DUCK sets $name itself.")
    name to value
}

class AddressProblem(message: String) : Exception(message)

/** Plain HTTP would show the API key to anyone on the way, so only home addresses may use it. */
fun parseAddress(text: String): HttpUrl? {
    val s = text.trim().trimEnd('/')
    if (s.isEmpty()) return null
    val hasScheme = "://" in s
    val guess = (if (hasScheme) s else "https://$s").toHttpUrlOrNull()
        ?: throw AddressProblem("\"$s\" is not an address DUCK can use.")
    val local = isHomeHost(guess.host)
    val url = if (!hasScheme && local) "http://$s".toHttpUrlOrNull()!! else guess
    if (!url.isHttps && !local) throw AddressProblem("Use https:// for ${url.host}. Plain http is only safe at home.")
    if (url.query != null || url.username.isNotEmpty()) throw AddressProblem("Enter only the address, without a login or anything after it.")
    return url
}

fun isHomeHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) return true
    if (host == "::1" || host.startsWith("fd") && ':' in host) return true
    if ('.' !in host) return ':' !in host
    val p = host.split('.').map { it.toIntOrNull() ?: return false }
    if (p.size != 4) return false
    return p[0] == 10 || p[0] == 127 || p[0] == 192 && p[1] == 168 || p[0] == 172 && p[1] in 16..31 || p[0] == 100 && p[1] in 64..127
}
