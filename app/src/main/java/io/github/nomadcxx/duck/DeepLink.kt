package io.github.nomadcxx.duck

import java.net.URI

/** Navigation-only targets opened from duck:// links, widgets and notifications. */
sealed interface DeepLink {
    data class OpenTab(val tab: Tab, val libraryTab: String = "", val usenetSection: String = "", val homeAudiobooks: Boolean = false) : DeepLink
    data class OpenTitle(val kind: Kind, val id: Long) : DeepLink
    data class OpenAdd(val kind: Kind) : DeepLink
}

private val POSITIVE_ID = Regex("[1-9][0-9]{0,18}")

/** Strict whitelist parser for duck:// URIs. Rejects queries, fragments, credentials, ports and unknown paths. */
fun parseDeepLink(raw: String?): DeepLink? {
    if (raw.isNullOrEmpty() || raw.length > 128 || raw.any { it <= ' ' || it in "?#%@\\" }) return null
    if (!raw.startsWith("duck://", ignoreCase = true)) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!uri.scheme.equals("duck", ignoreCase = true)) return null
    if (uri.rawUserInfo != null || uri.port != -1 || uri.rawQuery != null || uri.rawFragment != null) return null
    val host = uri.rawAuthority?.lowercase() ?: return null
    val path = uri.rawPath.orEmpty()
    if ("//" in path || (path.length > 1 && path.endsWith("/"))) return null
    val segments = if (path.isEmpty() || path == "/") emptyList() else path.removePrefix("/").split("/")
    return when (segments.size) {
        0 -> when (host) {
            "home" -> DeepLink.OpenTab(Tab.Home)
            "audiobooks", "books" -> DeepLink.OpenTab(Tab.Home, homeAudiobooks = true)
            "now" -> DeepLink.OpenTab(Tab.Usenet)
            "usenet" -> DeepLink.OpenTab(Tab.Usenet, usenetSection = USENET_QUEUE)
            "activity" -> DeepLink.OpenTab(Tab.Usenet, usenetSection = USENET_HISTORY)
            "torrents" -> DeepLink.OpenTab(Tab.Torrents)
            "library" -> DeepLink.OpenTab(Tab.Library)
            "calendar" -> DeepLink.OpenTab(Tab.Library, libraryTab = COMING)
            "arriving" -> DeepLink.OpenTab(Tab.Library, libraryTab = "On the way")
            "shows" -> DeepLink.OpenTab(Tab.Library, libraryTab = Kind.Sonarr.many)
            "movies" -> DeepLink.OpenTab(Tab.Library, libraryTab = Kind.Radarr.many)
            "services" -> DeepLink.OpenTab(Tab.Services)
            else -> null
        }
        1 -> {
            val part = segments[0]
            when (host) {
                "sonarr", "radarr" -> {
                    if (!POSITIVE_ID.matches(part)) return null
                    val id = part.toLongOrNull()?.takeIf { it > 0 } ?: return null
                    DeepLink.OpenTitle(if (host == "sonarr") Kind.Sonarr else Kind.Radarr, id)
                }
                "add" -> when (part.lowercase()) {
                    "show" -> DeepLink.OpenAdd(Kind.Sonarr)
                    "movie" -> DeepLink.OpenAdd(Kind.Radarr)
                    else -> null
                }
                else -> null
            }
        }
        else -> null
    }
}
