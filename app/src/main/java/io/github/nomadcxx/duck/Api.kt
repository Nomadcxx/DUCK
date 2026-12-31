package io.github.nomadcxx.duck

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** NZBduck answered and said no. The message is for the person. */
class Refused(val code: Int, message: String) : Exception(message)

/** NZBduck could not be reached. */
open class Unreachable(message: String) : Exception(message)

/** It could not be reached, and nothing was sent, so sending later is safe. */
class NotReached(message: String) : Unreachable(message)

enum class Route { Home, Away }

val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

fun body(vararg fields: Pair<String, Any>): JsonObject = JsonObject(fields.associate { (k, v) ->
    k to when (v) {
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }
})

/** The services DUCK talks to. [root] is where each keeps its API. */
enum class Kind(val label: String, val root: String, val port: Int, val sessions: Boolean = false) {
    NZBduck("NZBduck", "api/v1", 8080),
    Sonarr("Sonarr", "api/v3", 8989),
    Radarr("Radarr", "api/v3", 7878),
    QBittorrent("qBittorrent", "api/v2", 8085, sessions = true),
    Plex2Jellyfin("Plex2Jellyfin", "api/v1", 5522, sessions = true),
}

/** One service at its home or away address. */
class Api(connection: Connection, val kind: Kind = Kind.NZBduck) {
    private val key = connection.key
    private val user = connection.user
    private val headers = connection.headers
    private val routes: List<Pair<Route, HttpUrl>> = listOfNotNull(
        parseAddress(connection.home)?.let { Route.Home to it },
        parseAddress(connection.away)?.let { Route.Away to it },
    )

    // Redirects are off: OkHttp would carry the key to whatever host they name.
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val prober = http.newBuilder().connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(4, TimeUnit.SECONDS).build()

    // Asking every indexer for releases can take a minute or two.
    private val patient = http.newBuilder().readTimeout(150, TimeUnit.SECONDS).build()

    // For changes, which can wait on an indexer. OkHttp resends a request by itself when a kept-open connection turns out dead, so these get a
    // fresh connection and no second try.
    private val once = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).retryOnConnectionFailure(false).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        // OkHttp also retries a 503 with Retry-After: 0, even with connection retries disabled.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }
        .eventListener(object : EventListener() { override fun requestHeadersStart(call: Call) { call.request().tag(Sent::class.java)?.started = true } }).build()
    private val routing = Mutex()
    private val signingIn = Mutex()

    /** Whether any of a request left the phone. */
    private class Sent { @Volatile var started = false }

    private class Place(val route: Route, val url: HttpUrl, val foundAt: Long) { @Volatile var cookie: String? = null }

    @Volatile private var current: Place? = null
    @Volatile private var loginRefused = false
    val route: Route? get() = current?.route

    /** Looks for the service again, for example once the phone may use the home network. */
    fun lookAgain() { current = null }

    suspend fun text(path: String, slow: Boolean = false): String = try {
        call(if (slow) patient else http, "GET", path, null)
    } catch (_: IOException) {
        current = null
        try {
            call(if (slow) patient else http, "GET", path, null)
        } catch (_: IOException) {
            current = null
            throw Unreachable("${kind.label} stopped answering.")
        }
    }

    suspend inline fun <reified T> get(path: String, slow: Boolean = false): T {
        val text = text(path, slow)
        return withContext(Dispatchers.Default) {
            try {
                json.decodeFromString<T>(text)
            } catch (_: SerializationException) {
                throw Unreachable("${kind.label} answered with something DUCK does not understand.")
            }
        }
    }

    /** Changes something. Never repeated by itself: a lost reply may still have been acted on. */
    suspend fun change(method: String, path: String, body: JsonObject? = null): String {
        val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
            ?: if (method == "DELETE") null else "{}".toRequestBody("application/json".toMediaType())
        return write(method, path, payload)
    }

    suspend fun form(path: String, vararg fields: Pair<String, String>) =
        write("POST", path, FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build())

    suspend fun write(method: String, path: String, payload: RequestBody?): String {
        repeat(2) {
            val sent = Sent()
            try { return call(once, method, path, payload, sent) } catch (_: IOException) {
                current = null
                if (sent.started) throw Unreachable("The connection dropped. Check before trying again, because it may have worked.")
                // Nothing left the phone, as when it just came home or went out. Look for the service again.
            }
        }
        throw NotReached("${kind.label} did not answer.")
    }

    /** A picture address and the headers it needs, or null while the service has not been found. */
    fun picture(path: String): Pair<String, Map<String, String>>? = current?.let { "${it.url.plain()}/${kind.root}/$path" to extra(it.route) + ("X-Api-Key" to key) }

    /** The owner's own headers go to the away address only, where something such as Cloudflare Access asks for them. */
    private fun extra(route: Route) = if (route == Route.Away) headers else emptyMap()

    private suspend fun call(client: OkHttpClient, method: String, path: String, payload: RequestBody?, sent: Sent? = null): String {
        val place = place()
        val used = place.cookie
        val first = send(client, place, method, path, payload, sent)
        // A refused request was not carried out, so it is safe to sign in and send it once more.
        val reply = if (kind.sessions && (first.code == 401 || first.code == 403) && key.isNotEmpty()) {
            signingIn.withLock { if (place.cookie == used) signIn(place) }
            sent?.started = false
            send(client, place, method, path, payload, sent)
        } else first
        if (reply.code !in 200..299) throw Refused(if (kind.sessions && reply.code == 403) 401 else reply.code, explain(reply.code, reply.text))
        return reply.text
    }

    private class Reply(val code: Int, val text: String, val cookies: List<String>)

    private suspend fun send(client: OkHttpClient, place: Place, method: String, path: String, payload: RequestBody?, sent: Sent? = null): Reply = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${place.url.plain()}/${kind.root}/$path").method(method, payload)
        extra(place.route).forEach { (n, v) -> request.header(n, v) }
        if (sent != null) request.tag(Sent::class.java, sent)
        if (!kind.sessions) request.header("X-Api-Key", key) else place.cookie?.let { request.header("Cookie", it) }
        client.newCall(request.build()).execute().use { r -> Reply(r.code, r.body.string(), r.headers("Set-Cookie")) }
    }

    /** One wrong password stops further tries: these services lock an address out after a few. */
    private suspend fun signIn(place: Place) {
        if (loginRefused) throw Refused(401, "${kind.label} did not accept the login.")
        val payload = if (kind == Kind.QBittorrent) FormBody.Builder().add("username", user).add("password", key).build()
        else body("password" to key).toString().toRequestBody("application/json".toMediaType())
        place.cookie = null
        val r = send(once, place, "POST", "auth/login", payload)
        // Older qBittorrent versions answer 200 "Fails." to a wrong password.
        if (r.code == 401 || r.code == 403 || r.text == "Fails.") { loginRefused = true; throw Refused(401, "${kind.label} did not accept the login.") }
        if (r.code == 429) { loginRefused = true; throw Refused(401, "${kind.label} has blocked logins for now, after too many wrong passwords.") }
        if (r.code !in 200..299) throw Refused(r.code, explain(r.code, r.text))
        place.cookie = r.cookies.joinToString("; ") { it.substringBefore(';') }.ifEmpty { null }
    }

    /** Finds an address where the service answers, home first. No key or password is sent while looking. */
    private suspend fun place(): Place {
        current?.let { if (it.route == Route.Home || routes.size == 1 || System.nanoTime() - it.foundAt < RECHECK) return it }
        return routing.withLock {
            val old = current
            if (old != null && (old.route == Route.Home || System.nanoTime() - old.foundAt < RECHECK)) return old
            val (route, url) = withContext(Dispatchers.IO) { routes.firstOrNull { (route, url) -> answers(route, url) } }
                ?: throw NotReached(if (routes.size > 1) "${kind.label} did not answer at home or away." else "${kind.label} did not answer.")
            Place(route, url, System.nanoTime()).also { it.cookie = old?.takeIf { o -> o.route == route }?.cookie; current = it }
        }
    }

    private fun answers(route: Route, url: HttpUrl): Boolean {
        val path = when (kind) {
            Kind.NZBduck, Kind.Plex2Jellyfin -> "api/v1/auth/status"
            Kind.Sonarr, Kind.Radarr -> "ping"
            Kind.QBittorrent -> "api/v2/app/version"
        }
        return try {
            prober.newCall(Request.Builder().url("${url.plain()}/$path").apply { extra(route).forEach { (n, v) -> header(n, v) } }.build()).execute().use { r ->
                val text = r.body.string()
                fun has(name: String) = r.isSuccessful && runCatching { name in (json.decodeFromString<JsonElement>(text) as JsonObject) }.getOrDefault(false)
                when (kind) {
                    Kind.NZBduck -> has("setup_complete")
                    Kind.Plex2Jellyfin -> has("authenticated")
                    Kind.Sonarr, Kind.Radarr -> has("status")
                    Kind.QBittorrent -> r.isSuccessful && Regex("v\\d+\\..*").matches(text) || r.code == 403 && text == "Forbidden"
                }
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun HttpUrl.plain() = toString().trimEnd('/')

    private fun explain(code: Int, text: String): String {
        val fields = runCatching { json.decodeFromString<JsonElement>(text) }.getOrNull().let { if (it is kotlinx.serialization.json.JsonArray) it.firstOrNull() else it } as? JsonObject
        val said = listOf("error", "errorMessage", "message").firstNotNullOfOrNull { (fields?.get(it) as? JsonPrimitive)?.content }
        return when {
            code == 401 && !kind.sessions -> "${kind.label} did not accept the API key."
            code == 401 || code == 403 -> "${kind.label} needs a login."
            code in 300..399 -> "That address sends you somewhere else, so DUCK stopped before sharing the key."
            !said.isNullOrBlank() -> said.replaceFirstChar { it.uppercase() }
            else -> "${kind.label} answered with error $code."
        }
    }

    private companion object { const val RECHECK = 60_000_000_000L }
}
