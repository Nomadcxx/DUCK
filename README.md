# DUCK

An Android remote for [NZBduck](https://github.com/Nomadcxx/NZBduck), Sonarr, Radarr, qBittorrent and Plex2Jellyfin. Connect any of them; none is required.

- **Home**: what is downloading, what is coming up, what was just added, and lists to discover and add from. Choose which rows show.
- **Now**: everything on the move from NZBduck and qBittorrent, with anything that needs you at the top.
- **Library**: shows and movies, with search, monitoring, editing, a calendar, wanted, collections, picking a release and importing a stuck download by hand.
- **Activity**: what finished and what failed.
- **Services**: connections, theme, backup, lock and widget.

## Adding
Open or share NZBs, torrents, links and magnets to DUCK from any app, and choose the category, tags and priority. If the service is out of reach, DUCK keeps what you added and sends it once the service answers while DUCK is open.

## Connections
Each service has a home and an away address. DUCK uses home when it answers. Plain HTTP is only allowed for home addresses, and an away address can have its own headers, for example for Cloudflare Access. Keys and passwords are encrypted with a key that never leaves the phone.

Discovery uses Radarr's own lists and TVmaze. A free TMDB key in Services adds more lists, genres, streaming services, cast and similar titles.

DUCK does not run in the background, so it sends no notifications. NZBduck can send its own through ntfy. There is no "search all missing" on purpose: on a large library it floods the indexers.

## Build
Needs Android 13 or newer to run, and JDK 17 or newer with the Android SDK (platform 37) to build.

    ./gradlew :app:testDebugUnitTest :app:assembleRelease

Release builds are signed with your own debug key, so keep `~/.android/debug.keystore` to install new builds over old ones. `-PtestApp` builds a second app beside the real one.

## Credits
Sonarr, Radarr, qBittorrent, Plex2Jellyfin and TMDB names and logos belong to their projects. This product uses the TMDB API but is not endorsed or certified by TMDB. Fonts: see [FONT-LICENSES.txt](FONT-LICENSES.txt).

## Licence
GPL-3.0, see [LICENSE](LICENSE). The logos and fonts named above keep their own terms.
