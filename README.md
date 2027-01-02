<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/svg/duck-lockup-dark.svg">
    <img src="docs/brand/svg/duck-lockup-light.svg" width="340" alt="DUCK">
  </picture>
  <p>
    <img src="https://img.shields.io/badge/Android-13%2B-14171C?style=for-the-badge&logo=android&logoColor=FFD21F" alt="Android 13+">
    <img src="https://img.shields.io/badge/Kotlin-Material%203-14171C?style=for-the-badge&logo=kotlin&logoColor=F97316" alt="Kotlin and Material 3">
    <img src="https://img.shields.io/badge/Usenet%20%C2%B7%20Torrents%20%C2%B7%20Arr%20%C2%B7%20Books-F97316?style=for-the-badge" alt="Usenet, Torrents, Arr and Audiobooks">
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-FFD21F?style=for-the-badge" alt="GPL-3.0"></a>
  </p>
  <p>Manage shows, movies, audiobooks and downloads on Android 13 or newer with a clean Material 3 remote.<br>
  Connect <a href="https://github.com/Nomadcxx/NZBduck">NZBduck</a>, Sonarr, Radarr, qBittorrent, Plex2Jellyfin and abook.link in any combination.</p>
</div>

<p align="center">
  <img src="docs/showcase.webp" width="320" alt="A tour of DUCK: browsing Home and the library, opening a movie, picking a release, watching it join the Usenet queue, checking a torrent, the Add list and the home screen widgets">
</p>

<p align="center"><sub>Find a movie, pick a release and watch it arrive. The tour uses made-up titles and sample servers.</sub></p>

<details>
<summary><strong>Screenshots</strong> · RubberDuck Daylight theme, Month calendar, Add and widgets</summary>

#### RubberDuck Daylight, Month calendar, Add & widgets

<p align="center">
  <img src="docs/screenshots/home-light.png" width="24%" alt="Home in RubberDuck Daylight light theme">
  <img src="docs/screenshots/calendar.png" width="24%" alt="Month calendar with show and movie markers">
  <img src="docs/screenshots/add.png" width="24%" alt="The Add list: movie, show, NZB or torrent">
  <img src="docs/screenshots/widgets.png" width="24%" alt="See-through Coming up and Downloads widgets on a home screen">
</p>

</details>

## Services & capabilities

| Service | Where it lives | What DUCK does |
| --- | --- | --- |
| **[NZBduck](https://github.com/Nomadcxx/NZBduck)** | **Usenet** | Dedicated Queue & History views, live speed sparkline, timed pause (presets or custom duration), queue reordering, password prompts, warnings and local-only history archiving without deleting from NZBduck. |
| **qBittorrent** | **Torrents** | Dedicated tab with download/upload speeds, alternative speed limits toggle, state filters (`Downloading`, `Seeding`, `Finished`, `Paused`, `Broken`), category & tag pills, sorting, multi-select batch actions, torrent history, and a page for each torrent with its files, trackers and peers. |
| **Sonarr** | **Home → Your library** | Add shows by title or `tvdb:ID`, browse your library, view **Coming up** as a list or month calendar, review **On the way**, **Wanted** and **History**, toggle monitoring, pick releases manually and run manual imports. |
| **Radarr** | **Home → Your library** | Add movies by title or `tmdb:ID`, pick quality profiles, root folders, availability and tags, browse **Collections**, **Coming up**, **Wanted** and **History**, pick releases and import files by hand. |
| **abook.link** | **Home → Books**, **Settings** | Native zero-daemon audiobook browser across all 9 major release boards, catalogue search, cover/narrator/format/duration details, one-tap unlock and automatic NZB resolution (`NZBKing` → `NZBIndex` → `EasyNews` → `Binsearch`) straight into NZBduck with the archive password and category (`audio`). |
| **Plex2Jellyfin** | **Settings** | Inspect daemon status, deferred files, housekeeping tasks and file traces directly from DUCK. |

```mermaid
flowchart LR
  duck["DUCK · Android 13+<br/>Material 3 · 5 Tabs · Widgets"] -->|Home / Away HTTPS| nzb["NZBduck<br/>Usenet Queue & History"]
  duck -->|Home / Away HTTPS| qb["qBittorrent<br/>Torrents & Speed Limits"]
  duck -->|Home / Away HTTPS| arr["Sonarr & Radarr<br/>Library · Calendar · Add"]
  duck -->|Home / Away HTTPS| p2j["Plex2Jellyfin<br/>Daemon & Housekeeping"]
  duck -.->|Bearer API key| abook["abook.link<br/>9 Release Boards & Unlock"]
  abook -.->|Search string| idx["NZBKing · NZBIndex<br/>EasyNews · Binsearch"]
  idx -.->|Validated NZB + password| nzb
  duck -.->|Optional key| disc["TMDB & TVmaze<br/>Discovery & Cast"]
```

## Highlights

- **Content-first Home & Discovery**: Switch between **For you**, **Movies**, **Shows** and (when configured) **Books** to browse the trending carousel, **Coming up**, **Just added**, recommendations and audiobook release boards. Works out of the box with Radarr and TVmaze, or add a free TMDB key in **Services** for genres, streaming providers, cast and similar titles. Open **Customise Home** to reorder or hide rows or enable compact posters.
- **Native Audiobooks (`abook.link`)**: Enter a `"Look up and unlock"` `abook.link` developer key under **Settings → Audiobooks** — no companion daemon needed. Browse trending and newly released books with covers and ratings, latest releases across `Sci-Fi`, `Fiction`, `History`, `Action & Adventure`, `Lectures`, `Science`, `Post-Apocalyptic`, `Politics` and `Philosophy`, search across boards, inspect full metadata, and unlock straight into NZBduck via NZBIndex and Binsearch out of the box (plus optional NZBKing and EasyNews logins for deeper retention).
- **Covers first**: No top bar. `Home`, `Usenet`, `Torrents` and `Settings` sit either side of one **Add** button for movies, shows, audiobooks, NZBs and torrents. Your library opens from its row on Home. Open **Settings → Navigation** to reorder tabs, choose your starting tab or toggle horizontal swipe navigation.
- **Share & offline outbox**: Share `.nzb` files, `.torrent` files, links or magnets directly to DUCK. If a downloader is unreachable, DUCK queues them safely in an offline outbox until it answers again.
- **Thoughtful library controls**: Search for missing episodes one show at a time (never flooding indexers), pick individual releases sorted by custom format score or rejection count, and handle manual imports without leaving your phone.
- **Obsidian & Daylight themes**: Matches NZBduck's DarkDuck Obsidian and RubberDuck Daylight palettes, including the top pipeline colour hairline that animates only while transfers are active.

## Home screen widgets, alerts & deep links

Open **Settings → Widgets** to pin and configure two resizable Android home screen widgets:

- **DUCK downloads**: Live download speed, direct pause/resume toggle and a scrollable active queue list with Usenet/Torrent colour bars, progress indicators and tap-to-open rows.
- **DUCK coming up**: Scrollable poster list covering the next 7, 14 or 30 days of shows, movies or both — with episode codes, local air times, status badges (`On disk`, `Missing`, `Today`) and per-row tap-to-open straight into the show or movie page.

Both widgets respect **Lock DUCK** automatically, redacting titles and hiding posters while locked.

Open **Settings → Notifications** for opt-in background checks via Android's `JobScheduler` (every 15, 30 or 60 minutes) for finished downloads, failures, password prompts and Sonarr/Radarr import issues. Lock screen notifications never reveal titles. For instant server push notifications, continue using ntfy in NZBduck.

<details>
<summary><strong>Supported read-only <code>duck://</code> deep links</strong></summary>

| Link | Destination |
| --- | --- |
| `duck://home` | Home dashboard |
| `duck://audiobooks` / `duck://books` | Home → Books (`abook.link` boards) |
| `duck://usenet` / `duck://now` | Usenet queue (NZBduck) |
| `duck://torrents` | Torrents workspace (qBittorrent) |
| `duck://library` | Library |
| `duck://calendar` | Library → Coming up |
| `duck://shows` / `duck://movies` | Library → Shows or Movies |
| `duck://activity` | Usenet → History |
| `duck://settings` / `duck://services` | Settings |
| `duck://sonarr/<id>` / `duck://radarr/<id>` | Open a specific show or movie |
| `duck://add/show` / `duck://add/movie` | Open the Sonarr or Radarr add screen |

</details>

## Security & reliability

| Area | Guarantee |
| --- | --- |
| Home & away routing | Set a local address, an away address or both. DUCK tries local first, requires HTTPS away from home, disables redirects so credentials never leak across hosts, and sends custom headers (e.g. Cloudflare Access) to the away route only. |
| Credential storage | Server keys, logins, custom headers, TMDB tokens, `abook.link` keys and optional NZBKing/EasyNews logins are encrypted at rest with Android Keystore (`AES-256-GCM`). |
| Encrypted backups | Save and restore password-protected `.duckbackup` files (`PBKDF2-HMAC-SHA256`, 600,000 rounds + `AES-256-GCM`) covering services, `abook.link`/indexer config, layout, widgets and archived history. Notifications stay opt-in per device. |
| Cover lookups | When `abook.link` is connected, DUCK looks up covers and ratings by sending book titles and authors to Audible, Apple Books and Open Library. No account or key is sent. |
| Privacy & Lock DUCK | Optional biometric/device lock hides in-app screens, redacts home screen widget titles and posters, and keeps lock-screen alerts generic. |
| Safe writes & NZB checks | State-changing requests run once on a fresh connection with `503` auto-retry disabled so dropped replies never duplicate adds or unlocks. Resolved NZBs are XXE-checked, structure-validated and normalised to UTF-8 before being sent to NZBduck. |

## Installation

### A · Release APK (recommended)

Download the latest APK from the [GitHub Releases](https://github.com/Nomadcxx/DUCK/releases) page (every `v*` tag automatically builds and attaches a release APK + `SHA256SUMS.txt` via GitHub Actions) on Android 13 or newer. Open **Services** to connect your servers, or tap **Restore a backup** to import an existing `.duckbackup`.

<details>
<summary><strong>B · Build from source</strong></summary>

Use **JDK 25**, **Android SDK Platform 37.1** and **Build Tools 37.0.0** to match CI.

```bash
git clone https://github.com/Nomadcxx/DUCK.git
cd DUCK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

The built APK lands in `app/build/outputs/apk/release/`. Local release builds sign with `~/.android/debug.keystore` — keep that keystore so future builds install cleanly as upgrades.

- Add `-PtestApp` to install a separate side-by-side copy (`io.github.nomadcxx.duck.test`).
- Add `-PunsignedRelease` to reproduce the CI unsigned release build locally.

</details>

## Credits

Sonarr, Radarr, qBittorrent, Plex2Jellyfin, abook.link and TMDB names and logos belong to their respective projects. This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming availability comes from JustWatch. See [FONT-LICENSES.txt](FONT-LICENSES.txt) for bundled font licences.

## Licence

[GPL-3.0](LICENSE). Third-party logos and fonts keep their own licences.

---

<a href="https://github.com/Nomadcxx"><img src="https://raw.githubusercontent.com/Nomadcxx/Nomadcxx/main/assets/rama-mark.svg" height="22" alt="RAMA"></a> — clean-room tooling for self-hosted media servers.
[More projects →](https://github.com/Nomadcxx) · [Sponsor](https://github.com/sponsors/Nomadcxx) ❤️
