package io.github.nomadcxx.duck

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Where a service is and what opens it: an API key, or a password with a user name where one is needed. */
@Serializable
data class Connection(val home: String, val away: String, val key: String, val user: String = "", /** Sent to the away address only. */ val headers: Map<String, String> = emptyMap()) {
    // Never the secrets, wherever this ends up being printed.
    override fun toString() = "Connection"

    /** Whether this still points at the server [other] does. One address in common is enough, as adding an away address is common. */
    fun sameServer(other: Connection): Boolean {
        fun same(a: String, b: String) = a.isNotBlank() && a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)
        return same(home, other.home) || same(away, other.away)
    }
}

private val HEADER_NAME = Regex("[A-Za-z0-9-]+")
private val FORBIDDEN_HEADERS = setOf("host", "cookie", "x-api-key", "content-length", "content-type", "transfer-encoding", "connection")

/** Reads "Name: value" lines. */
fun parseHeaders(text: String): Map<String, String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.associate { line ->
    val name = line.substringBefore(':').trim(); val value = line.substringAfter(':', "").trim()
    validateHeaderEntry(name, value)
    name to value
}

fun validateHeaderEntry(name: String, value: String) {
    if (!HEADER_NAME.matches(name) || value.isEmpty() || !isValidHeaderValue(value)) throw AddressProblem("Write each header as Name: value.")
    if (name.lowercase() in FORBIDDEN_HEADERS) throw AddressProblem("DUCK sets $name itself.")
}

fun validateHeaders(headers: Map<String, String>) {
    headers.forEach { (name, value) -> validateHeaderEntry(name, value) }
}

/** True when [value] can be passed safely into an HTTP header without OkHttp throwing IllegalArgumentException. */
fun isValidHeaderValue(value: String): Boolean = value.all { it == '\t' || it in ' '..'~' }

class AddressProblem(message: String) : Exception(message)

/** Plain HTTP would show the API key to anyone on the way, so only home addresses may use it. */
fun parseAddress(text: String, requireHttps: Boolean = false): HttpUrl? {
    val s = text.trim().trimEnd('/')
    if (s.isEmpty()) return null
    val hasScheme = "://" in s
    val guess = (if (hasScheme) s else "https://$s").toHttpUrlOrNull()
        ?: throw AddressProblem("\"$s\" is not an address DUCK can use.")
    val local = isHomeHost(guess.host)
    val url = if (!hasScheme && local && !requireHttps) "http://$s".toHttpUrlOrNull()!! else guess
    if (requireHttps && !url.isHttps) throw AddressProblem("Use https:// for ${url.host}. Away addresses always need HTTPS.")
    if (!url.isHttps && !local) throw AddressProblem("Use https:// for ${url.host}. Plain http is only safe at home.")
    if (url.query != null || url.username.isNotEmpty() || url.password.isNotEmpty() || '#' in s) {
        throw AddressProblem("Enter only the address, without a login or anything after it.")
    }
    return url
}

private val IPV6_ULA = Regex("^f[cd][0-9a-f]{2}:.*", RegexOption.IGNORE_CASE)
private val IPV6_LINK_LOCAL = Regex("^fe[89ab][0-9a-f]:.*", RegexOption.IGNORE_CASE)

fun isHomeHost(host: String): Boolean {
    val h = host.trim().lowercase().removeSurrounding("[", "]")
    if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
    if (h == "::1" || IPV6_ULA.matches(h)) return true
    if ('.' !in h) return ':' !in h
    val p = h.split('.').map { it.toIntOrNull() ?: return false }
    if (p.size != 4 || p.any { it !in 0..255 }) return false
    return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 100 && p[1] in 64..127)
}

/** True for home/LAN hosts plus link-local, unspecified and IPv6 link-local addresses (for SSRF defense). */
fun isLocalOrPrivateHost(host: String): Boolean {
    val h = host.trim().lowercase().removeSurrounding("[", "]")
    if (h.isEmpty() || isHomeHost(h)) return true
    if (h == "::" || h == "0:0:0:0:0:0:0:0" || IPV6_LINK_LOCAL.matches(h)) return true
    val p = h.split('.').map { it.toIntOrNull() ?: return false }
    if (p.size != 4 || p.any { it !in 0..255 }) return false
    return p[0] == 0 || (p[0] == 169 && p[1] == 254)
}

/** Process-wide shared OkHttp pools and safety interceptors so clients never leak threads or send remote cleartext. */
object SharedHttp {
    val cleartextGuard = Interceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps && !isHomeHost(req.url.host)) {
            throw IOException("Refused plain HTTP connection to remote host ${req.url.host}")
        }
        chain.proceed(req)
    }

    val base: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(cleartextGuard)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val oncePool: ConnectionPool = ConnectionPool(0, 1, TimeUnit.SECONDS)
}

/** Executes an OkHttp [Call] while honoring coroutine cancellation immediately via [Call.cancel]. */
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { try { cancel() } catch (_: Throwable) {} }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

/** Reads at most [limit] bytes from [stream], throwing [IOException] if exceeded. */
fun readBoundedBytes(stream: InputStream, limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16384)
    var total = 0L
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw IOException("Response exceeded $limit bytes")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

fun readBoundedText(stream: InputStream, limit: Long): String =
    String(readBoundedBytes(stream, limit), StandardCharsets.UTF_8)
