package io.github.nomadcxx.duck

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.security.ProviderException
import java.time.LocalDate
import javax.crypto.AEADBadTagException

class CoreTest {
    private fun name(s: String) = ReleaseName.parse(s).let { "${it.title}|${it.detail}|${it.quality}" }

    @Test fun releaseNames() {
        assertEquals("Sintel|S02E07|2160p", name("Sintel.S02E07.The.Dragons.Keeper.2160p.WEB-DL-DEMO"))
        assertEquals("Sintel|S02E07E08|1080p", name("Sintel.S02E07E08.1080p.WEB"))
        assertEquals("Sintel|S02|1080p", name("Sintel S02 1080p"))
        assertEquals("A Writer · A Book #6|2026|", name("A Writer · A Book #6 · 2026"))
        assertEquals("Big Buck Bunny|2026|2160p", name("Big.Buck.Bunny.2026.2160p.UHD.nzb"))
        assertEquals("Bunny 2049|2017|1080p", name("Bunny.2049.2017.1080p.BluRay"))
        assertEquals("1984|1984|720p", name("1984.1984.720p"))
        assertEquals("Late Duck|2026-12-30|1080p", name("Late.Duck.2026.12.30.1080p"))
        assertEquals("Author - A Book, Vol. 2||", name("Author - A Book, Vol. 2"))
        assertEquals("a81f0c||", name("a81f0c"))
        assertTrue(ReleaseName.parse("...").title.isNotEmpty())
    }

    @Test fun addressesProtectTheKeyAndEnforceAwayHttpsAndStrictIpv6Ula() {
        assertEquals("http://192.168.1.10:8080/", parseAddress("192.168.1.10:8080").toString())
        assertEquals("https://duck.example.com/", parseAddress("duck.example.com/").toString())
        assertEquals("http://[fd12:3456::1]:8080/", parseAddress("http://[fd12:3456::1]:8080").toString())
        assertNull(parseAddress("  "))
        for (bad in listOf(
            "http://duck.example.com", "http://8.8.8.8", "http://172.32.0.1",
            "https://u:p@duck.example.com", "https://duck.example.com/?a=1",
            "ftp://192.168.1.10", "http://fda.example.com",
            "http://[fd::1]:8080", "http://[fda::1]:8080", "http://[fd0::1]:8080",
        )) {
            assertThrows(bad, AddressProblem::class.java) { parseAddress(bad) }
        }

        // Away addresses strictly require HTTPS even for LAN/single-label hosts.
        assertThrows(AddressProblem::class.java) { parseAddress("http://192.168.1.10:8080", requireHttps = true) }
        assertThrows(AddressProblem::class.java) { parseAddress("http://homebox:8080", requireHttps = true) }
        assertThrows(AddressProblem::class.java) { Api(Connection("", "http://192.168.1.10:8080", "secret")) }
        assertEquals("https://192.168.1.10:8080/", parseAddress("192.168.1.10:8080", requireHttps = true).toString())

        // SSRF defense classifies link-local, unspecified, loopback and RFC1918/ULA as private.
        for (priv in listOf("localhost", "127.0.0.1", "192.168.1.1", "10.0.0.1", "169.254.169.254", "0.0.0.0", "::1", "fe80::1", "fd12::1")) {
            assertTrue("Should be private: $priv", isLocalOrPrivateHost(priv))
        }
        assertFalse(isLocalOrPrivateHost("abook.link"))
        assertFalse(isLocalOrPrivateHost("93.184.216.34"))
    }

    private fun server(vararg replies: MockResponse) = MockWebServer().apply { replies.forEach { enqueue(it) }; start() }
    private fun ok(body: String) = MockResponse(body = body)
    private val hello = ok("""{"setup_complete":true,"version":"4"}""")

    @Test fun readsAQueueWithoutSendingTheKeyWhileLooking() = runBlocking {
        server(hello, ok("""{"paused":false,"new_field":1,"items":[{"id":7,"name":"A.2026","state":"held","password_until":99,"percentage":66.5,"reason":null}]}""")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "secret"))
            val item = api.queue().items!!.single()
            assertTrue(item.needsPassword)
            assertEquals(Route.Home, api.route)
            assertNull(s.takeRequest().headers["X-Api-Key"])
            assertEquals("secret", s.takeRequest().headers["X-Api-Key"])
        }
    }

    @Test fun usesAwayWhenSomethingElseAnswersAtHome() = runBlocking {
        server(ok("<html>router</html>")).use { router ->
            server(hello, ok("""{"items":null}""")).use { away ->
                val api = Api(Connection(router.url("/").toString(), away.url("/").toString(), "secret"), requireHttpsAway = false)
                api.queue()
                assertEquals(Route.Away, api.route)
                assertNull(router.takeRequest().headers["X-Api-Key"])
                assertEquals(1, router.requestCount)
            }
        }
    }

    @Test fun doesNotFollowRedirectsWithTheKey() = runBlocking {
        server().use { other ->
            server(hello, MockResponse.Builder().code(302).setHeader("Location", other.url("/")).build()).use { s ->
                val e = runCatching { Api(Connection(s.url("/").toString(), "", "secret")).queue() }.exceptionOrNull()
                assertTrue(e is Refused)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun neverRepeatsAChange() = runBlocking {
        server(hello, MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.ShutdownConnection).build(), ok("{}"), ok("{}")).use { s ->
            val e = runCatching { Api(Connection(s.url("/").toString(), "", "k")).change("DELETE", "queue/7") }.exceptionOrNull()
            assertTrue("$e", e is Unreachable)
            assertEquals(2, s.requestCount)
        }
        val busy = MockResponse.Builder().code(503).setHeader("Retry-After", "0").build()
        server(ok("""{"status":"OK"}"""), busy, ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Radarr)
            val e = runCatching { api.change("POST", "movie", body("tmdbId" to 9)) }.exceptionOrNull()
            assertEquals(2, s.requestCount)
            assertTrue(e is Refused)
        }
    }

    @Test fun passesOnWhatNzbduckSaid() = runBlocking {
        server(hello, MockResponse(code = 400, body = """{"error":"no such queued job"}""")).use { s ->
            val e = runCatching { Api(Connection(s.url("/").toString(), "", "k")).change("POST", "queue/7/pause") }.exceptionOrNull()
            assertEquals("No such queued job", e?.message)
        }
    }

    @Test fun wording() {
        val q = Queue()
        val item = QueueItem(1, state = "downloading", percentage = 66.9)
        assertEquals("Downloading 66%", item.says(q))
        assertEquals("Paused with the queue", item.says(q.copy(paused = true)))
        assertEquals("Downloaded, next to unpack", item.copy(state = "verifying").says(q.copy(postJob = 9)))
        assertEquals(Track(1, .5f), item.copy(state = "held", passwordUntil = 5).track())
        assertEquals(Track(0, .7f, true), HistoryItem(1, state = "failed").track())
        val locked = HistoryItem(1, state = "failed", reason = "encrypted archive needs a usable password", stages = listOf(Stage("Download"), Stage("Extract")))
        assertEquals("Stopped after downloading", locked.says()); assertTrue(locked.wantsPassword)
        assertEquals("4.8 GiB", size(5153960755)); assertEquals("512 B", size(512)); assertEquals("0 B", size(-1))
        assertEquals("17 s", duration(17)); assertEquals("1 h 1 min", duration(3661))
    }

    @Test fun splitsThePasswordOffAFileName() {
        assertEquals("A.2026" to "p{1}", splitPassword("A.2026{{p{1}}}.nzb"))
        assertEquals("A.2026" to "", splitPassword("A.2026.NZB"))
        assertEquals("A{b}" to "", splitPassword("A{b}.torrent"))
    }

    @Test fun signsInOnceKeepsSessionAndSendsBoundedTorrentQuery() = runBlocking {
        val login = MockResponse.Builder().code(204).addHeader("Set-Cookie", "QBT_SID_1=abc; HttpOnly; path=/").build()
        server(MockResponse(code = 403, body = "Forbidden"), MockResponse(code = 403, body = "Forbidden"), login, ok("v5.3.1"), ok("[]"), ok("[]")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "p&w", "me"), Kind.QBittorrent)
            assertEquals("v5.3.1", api.version())
            api.torrents("downloading")
            api.torrents("completed", sort = "completion_on", limit = 100)
            s.takeRequest(); assertNull(s.takeRequest().headers["Cookie"])
            assertEquals("username=me&password=p%26w", s.takeRequest().body!!.utf8())
            assertEquals("QBT_SID_1=abc", s.takeRequest().headers["Cookie"])
            assertEquals("QBT_SID_1=abc", s.takeRequest().headers["Cookie"])
            val bounded = s.takeRequest()
            assertEquals("QBT_SID_1=abc", bounded.headers["Cookie"])
            assertEquals("completed", bounded.url.queryParameter("filter"))
            assertEquals("completion_on", bounded.url.queryParameter("sort"))
            assertEquals("true", bounded.url.queryParameter("reverse"))
            assertEquals("100", bounded.url.queryParameter("limit"))
        }
    }

    @Test fun stopsAfterOneWrongPassword() = runBlocking {
        val no = MockResponse(code = 401, body = """{"error":"Invalid password"}""")
        server(ok("""{"enabled":true,"authenticated":false}"""), no, no, no, no).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "wrong"), Kind.Plex2Jellyfin)
            repeat(3) { assertEquals(401, (runCatching { api.daemon() }.exceptionOrNull() as Refused).code) }
            var logins = 0
            repeat(s.requestCount) { if (s.takeRequest().url.encodedPath.endsWith("auth/login")) logins++ }
            assertEquals(1, logins)
        }
    }

    @Test fun waitsOutABlockedLoginInsteadOfGivingUp() = runBlocking {
        var blocked = true
        var logins = 0
        MockWebServer().apply {
            dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) = when {
                    request.url.encodedPath.endsWith("auth/login") -> { logins++; if (blocked) MockResponse(code = 429) else MockResponse(headers = okhttp3.Headers.headersOf("Set-Cookie", "SID=a; path=/")) }
                    request.url.encodedPath.endsWith("transfer/info") && request.headers["Cookie"] == null -> MockResponse(code = 403)
                    else -> ok("v5.1.0")
                }
            }
            start()
        }.use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "pw", "me"), Kind.QBittorrent, loginPause = 300_000_000L)
            // Not a 401, which would ask the person for a new password.
            repeat(3) { assertEquals(429, (runCatching { api.text("transfer/info") }.exceptionOrNull() as Refused).code) }
            assertEquals(1, logins)
            blocked = false
            Thread.sleep(350)
            assertEquals("v5.1.0", api.text("transfer/info"))
            assertEquals(2, logins)
        }
    }

    @Test fun onlyALostKeyIsReplaced() {
        assertTrue(lostForGood(java.security.UnrecoverableKeyException()))
        assertFalse(lostForGood(java.security.InvalidKeyException("busy")))
        assertFalse(lostForGood(java.security.GeneralSecurityException("busy")))
    }

    @Test fun knowsWhenAnEditedConnectionIsTheSameServer() {
        val old = Connection("192.168.1.10:8989", "https://tv.example.com", "k")
        assertTrue(old.sameServer(old.copy(key = "new")))
        assertTrue(old.sameServer(Connection("192.168.1.10:8989/", "", "k")))
        assertTrue(old.sameServer(Connection("192.168.1.99:8989", "https://tv.example.com", "k")))
        assertFalse(old.sameServer(Connection("192.168.1.99:8989", "", "k")))
        assertFalse(Connection("a:1", "", "k").sameServer(Connection("b:1", "", "k")))
    }

    @Test fun aPageRemembersOnlyWhatItReadForTheSameThing() {
        val page = PageMemory()
        page.put(7, "shows", listOf(Kind.Sonarr, 1L))
        assertEquals("shows", page.get(7, listOf(Kind.Sonarr, 1L)))
        assertNull(page.get(7, listOf(Kind.Sonarr, 2L)))
        assertNull(page.get(8, listOf(Kind.Sonarr, 1L)))
        assertNotEquals(page.id, PageMemory().id)
    }

    @Test fun aSilentTrackerHasNoCounts() {
        assertEquals("Working, 41 seeding, 0 downloading", Tracker(status = 2, seeds = 41).says())
        assertEquals("Connection refused", Tracker(status = 4, msg = "Connection refused", seeds = -1, leeches = -1).says())
        assertEquals("Not working", Tracker(status = 4, msg = "<none>", seeds = -1, leeches = -1).says())
    }

    @Test fun aFinishedTorrentLooksFinished() {
        assertEquals(Track(0, 1f, single = true), Torrent("a", state = "stalledUP", progress = 1.0).track())
        assertEquals(Track(0, .4f, true, single = true), Torrent("a", state = "error", progress = .4).track())
    }

    @Test fun aFailedLinkIsNotCountedAsNoneOfNone() = runBlocking {
        val s = server(ok("v5.1.0"), ok("""{"success_count":1,"failure_count":1,"pending_count":0}"""))
        val api = Api(Connection(s.url("/").toString(), "", "", ""), Kind.QBittorrent)
        val said = attempt { api.addTorrent("magnet:?xt=urn:btih:x", emptyList(), "", "", emptySet(), false) }
        assertEquals("qBittorrent did not add that. It may already have it.", said)
        s.close()
    }

    @Test fun changesOnlyTheSeasonAskedFor() = runBlocking {
        val show = """{"id":5,"path":"/tv/A","odd":{"kept":1},"seasons":[{"seasonNumber":1,"monitored":true,"x":2},{"seasonNumber":2,"monitored":true}]}"""
        server(ok("""{"status":"OK"}"""), ok(show), ok("{}")).use { s ->
            Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr).monitorSeason(5, 1, false)
            repeat(2) { s.takeRequest() }
            assertEquals(show.replaceFirst("\"monitored\":true", "\"monitored\":false"), s.takeRequest().body!!.utf8())
        }
    }

    @Test fun addingSendsTheWholeLookupBackWithTheChoices() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("""[{"title":"A","tvdbId":9,"odd":true,"path":"/old"},{"title":"B","tvdbId":"not a number"}]"""), ok("""{"id":17,"tvdbId":9,"title":"A"}""")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr)
            val added = api.addTitle(api.find("a b&c").single(), 4, "/tv", false, Extras("firstSeason", "anime", false))
            assertEquals(17L, added.id)
            s.takeRequest(); assertEquals("a b&c", s.takeRequest().url.queryParameter("term"))
            val sent = s.takeRequest().body!!.utf8()
            assertFalse("/old" in sent)
            for (part in listOf("\"odd\":true", "\"qualityProfileId\":4", "\"rootFolderPath\":\"/tv\"", "\"monitor\":\"firstSeason\"", "\"seriesType\":\"anime\"", "\"seasonFolder\":false", "\"searchForMissingEpisodes\":false")) assertTrue(part, part in sent)
        }
    }

    @Test fun comingIsolatedReturnsPartialCalendarWhenOneManagerIsOffline() = runBlocking {
        val today = LocalDate.of(2026, 12, 31)
        val offlineUrl = server().let { s -> s.url("/").toString().also { s.close() } }
        server(ok("""{"status":"OK"}"""), ok("""[{"id":7,"title":"Sunfield","digitalRelease":"2026-12-31T00:00:00Z"}]""")).use { radarrSrv ->
            val sonarrApi = Api(Connection(offlineUrl, "", "k"), Kind.Sonarr)
            val radarrApi = Api(Connection(radarrSrv.url("/").toString(), "", "k"), Kind.Radarr)
            val (items, problems) = comingIsolated(listOf(sonarrApi, radarrApi), today, today.plusDays(7))
            assertEquals(1, items.size)
            assertEquals("Sunfield", items.single().title)
            assertEquals(1, problems.size)
        }
    }

    @Test fun sortsShowsIntoNewAndPopular() {
        fun e(id: Long, weight: Int, began: String, type: String = "Scripted") = MazeEpisode(MazeShow(id, "S$id", type, premiered = began, weight = weight, summary = "<p>A &amp; B</p>", image = MazeImage("http://i/x"), externals = MazeIds(id)))
        val today = LocalDate.of(2026, 12, 31)
        val rows = shelves(listOf(e(1, 5, "2026-12-01"), e(2, 9, "2010-01-01"), e(2, 9, "2010-01-01"), e(3, 99, "2026-12-20", "News"), e(4, 7, "2026-12-20")), today)
        assertEquals(listOf(4L, 1L), rows[0].picks.map { it.tvdb }); assertEquals(listOf(2L), rows[1].picks.map { it.tvdb })
        assertEquals("A & B", rows[1].picks[0].overview); assertEquals("https://i/x", rows[1].picks[0].poster)
    }

    @Test fun wordsForTheLibrary() {
        val movie = Title(monitored = true, isAvailable = true)
        assertEquals("Missing", movie.says(Kind.Radarr)); assertTrue(movie.wanting(Kind.Radarr)); assertEquals("Not out yet", movie.copy(isAvailable = false).says(Kind.Radarr))
        assertEquals("2 missing", Title(monitored = true, statistics = Statistics(3, 5)).says(Kind.Sonarr))
        assertEquals("Paused at 50%", Torrent("a", state = "stoppedDL", progress = .5).says()); assertEquals("Finished", Torrent("a", state = "pausedUP", progress = 1.0).says())
        val d = LocalDate.of(2026, 12, 1)
        assertEquals("Disc", Title(inCinemas = "2026-12-02T00:00:00Z", physicalRelease = "2026-12-05").outOn(d, d.plusDays(9))?.second)
    }

    @Test fun readsTmdb() = runBlocking {
        server(
            ok("""{"page":1,"total_pages":3,"results":[{"id":7,"name":"A","first_air_date":"2026-01-02","poster_path":"/p.jpg","vote_average":8.1},{"id":8,"name":"No poster","poster_path":null}]}"""),
            ok("""{"runtime":null,"episode_run_time":[42],"credits":{"cast":[{"id":1,"name":"N","character":"C","profile_path":null}]},"videos":{"results":[{"site":"YouTube","type":"Clip","key":"c"},{"site":"YouTube","type":"Trailer","key":"t"}]},"external_ids":{"tvdb_id":55},"watch/providers":{"results":{"AU":{"flatrate":[{"provider_id":8,"provider_name":"Netflix"}]},"US":{"buy":[]}}}}"""),
            MockResponse(code = 401),
        ).use { s ->
            val t = Tmdb("0123456789abcdef0123456789abcdef", s.url("/3/"), "AU")
            val (picks, more) = t.page("trending/tv/week", Kind.Sonarr, 1)
            assertEquals(7L, picks.single().tmdb); assertEquals(2026, picks.single().year); assertTrue(more)
            val asked = s.takeRequest().url
            assertEquals("/3/trending/tv/week", asked.encodedPath); assertEquals("1", asked.queryParameter("page")); assertNotNull(asked.queryParameter("api_key"))
            val d = t.detail(Kind.Sonarr, 7)
            assertEquals("t", d.trailer); assertEquals(55L, d.ids.tvdb); assertEquals(listOf("Netflix"), t.streaming(d)); assertEquals(listOf(42), d.episodeRuntime)
            assertEquals("TMDB did not accept the key.", runCatching { t.check() }.exceptionOrNull()?.message)
        }
    }

    @Test fun addsTorrentsWithCategoryAndTags() = runBlocking {
        server(MockResponse(code = 403, body = "Forbidden"), ok("""{"success_count":2,"pending_count":0,"failure_count":0}"""), ok("""{"success_count":1,"pending_count":0,"failure_count":1}"""), ok("Fails.")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "", ""), Kind.QBittorrent)
            val two = listOf(Taken("a.torrent", "d1:a".toByteArray()), Taken("b.torrent", "d1:b".toByteArray()))
            api.addTorrent("", two, "ignored for two", "films", setOf("x", "y"), true)
            val requests = generateSequence { s.takeRequest() }
            val sent = requests.first { it.url.encodedPath.endsWith("torrents/add") }.body!!.utf8()
            for (part in listOf("a.torrent", "b.torrent", "name=\"category\"", "films", "x,y", "name=\"stopped\"", "name=\"paused\"")) assertTrue(part, part in sent)
            assertFalse("rename" in sent); assertFalse("name=\"urls\"" in sent)
            assertTrue("1 of 2" in runCatching { api.addTorrent("", two, "", "", emptySet(), false) }.exceptionOrNull()!!.message!!)
            assertTrue(runCatching { api.addTorrent("magnet:?x", emptyList(), "", "", emptySet(), false) }.exceptionOrNull() is Refused)
        }
        assertEquals(setOf("a", "b c"), Torrent("h", tags = "a, b c").tagged); assertEquals(emptySet<String>(), Torrent("h").tagged)
    }

    @Test fun knowsWhatALinkIsAndSanitizesSharedNames() {
        assertTrue(Incoming("https://x/y.torrent?k=1").torrent); assertTrue(Incoming("MAGNET:?xt=1").torrent); assertFalse(Incoming("https://x/y.nzb").torrent)
        assertEquals("book.nzb", sanitizeSharedName("../../evil/path/book.nzb", torrent = false))
        assertEquals("book.torrent", sanitizeSharedName("C:\\tmp\\book.torrent\r\n", torrent = true))
        assertEquals("shared.nzb", sanitizeSharedName("../..", torrent = false))
        assertEquals("shared.torrent", sanitizeSharedName("\u0000\u0007", torrent = true))
        assertTrue(sanitizeSharedName("a".repeat(300), torrent = false).length <= 180)
    }

    @Test fun addsWithTheLessCommonChoices() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("""[{"title":"B","tmdbId":11},{"title":"A","tmdbId":9}]"""), MockResponse(code = 201, body = """{"id":23,"tmdbId":9,"title":"A"}""")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Radarr)
            val added = api.addTitle(api.findById(9)!!, 1, "/m", true, Extras("none", available = "announced", tags = setOf(3)))
            assertEquals(23L, added.id)
            s.takeRequest(); assertEquals("tmdb:9", s.takeRequest().url.queryParameter("term"))
            val request = s.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v3/movie", request.url.encodedPath)
            val sent = request.body!!.utf8()
            assertTrue("\"searchForMovie\":true" in sent)
            assertTrue("\"tmdbId\":9" in sent)
            for (part in listOf("\"monitored\":false", "\"minimumAvailability\":\"announced\"", "\"tags\":[3]", "\"monitor\":\"none\"")) assertTrue(part, part in sent)
        }
    }

    @Test fun onlyAddsANewExactMatchAndChecksTheReceipt() = runBlocking {
        val results = ok("""[{"title":"A","tvdbId":7},{"id":2,"title":"A","tvdbId":7},{"title":"B","tvdbId":8},{"title":"C"}]""")
        server(ok("""{"status":"OK"}"""), results, results, results, ok("""{"id":3,"tvdbId":7}""")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr)
            assertNull(api.findById(0))
            assertNull(api.findById(9))
            val existing = api.findById(7)!!
            assertEquals(2L, existing.title.id)
            assertTrue(runCatching { api.addTitle(existing, 1, "/tv", false) }.exceptionOrNull() is Refused)
            val new = api.findById(8)!!
            assertTrue(runCatching { api.addTitle(new, 0, "/tv", true) }.exceptionOrNull() is Refused)
            assertTrue(runCatching { api.addTitle(new, 1, "/tv", true) }.exceptionOrNull() is Unreachable)
            assertEquals(5, s.requestCount)
            s.takeRequest(); assertEquals("tvdb:9", s.takeRequest().url.queryParameter("term"))
        }
    }

    @Test fun editsAndDeletesATitle() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("{}"), ok("{}"), ok("{}"), ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr)
            api.edit(7, 3, "seriesType" to "anime", setOf(2)); api.deleteTitle(7, files = false, never = true); api.deleteFile(9)
            s.takeRequest()
            val put = s.takeRequest(); assertEquals("PUT", put.method); assertTrue(put.url.encodedPath.endsWith("series/editor"))
            val sent = put.body!!.utf8()
            for (part in listOf("\"seriesIds\":[7]", "\"qualityProfileId\":3", "\"seriesType\":\"anime\"", "\"tags\":[2]", "\"applyTags\":\"replace\"")) assertTrue(part, part in sent)
            // A folder in the call would make Sonarr move files.
            assertFalse("ath" in sent)
            val gone = s.takeRequest(); assertEquals("DELETE", gone.method); assertEquals("false", gone.url.queryParameter("deleteFiles")); assertEquals("true", gone.url.queryParameter("addImportListExclusion"))
            assertTrue(s.takeRequest().url.encodedPath.endsWith("episodefile/9"))
        }
    }

    @Test fun queueRemovalKeepsFilesUnlessRequested() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("{}"), ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Radarr)
            api.dropFromQueue(5, removeFiles = false, blocklist = true)
            api.dropFromQueue(6, removeFiles = true, blocklist = false)
            s.takeRequest()
            assertEquals("removeFromClient=false&blocklist=true", s.takeRequest().url.query)
            assertEquals("removeFromClient=true&blocklist=false", s.takeRequest().url.query)
        }
    }

    @Test fun sortsAndReadsSpeeds() {
        assertEquals(12_582_912L, speedFrom("12")); assertEquals(1_572_864L, speedFrom("1,5")); assertNull(speedFrom("fast")); assertNull(speedFrom("-1")); assertEquals(0L, speedFrom("0"))
        val a = Title(1, "A", added = "2026-01-01", year = 2000, statistics = Statistics(sizeOnDisk = 5)); val b = Title(2, "B", added = "2026-02-01", year = 1990, nextAiring = "2027-01-01T00:00:00Z")
        assertEquals(listOf(2L, 1L), listOf(a, b).inOrder(TitleOrder.Added).map { it.id }); assertEquals(listOf(1L, 2L), listOf(b, a).inOrder(TitleOrder.Size).map { it.id })
        assertEquals(listOf(2L, 1L), listOf(a, b).inOrder(TitleOrder.Next).map { it.id })
        val r = listOf(Release("x", 1, qualityWeight = 1, seeders = 9), Release("y", 1, qualityWeight = 5))
        assertEquals("y", r.inOrder(ReleaseOrder.Quality)[0].guid); assertEquals("x", r.inOrder(ReleaseOrder.Seeders)[0].guid)
        val rejected = Release("z", 1, customFormatScore = 100, rejected = true, rejections = listOf("size"))
        assertEquals("z", (r + rejected).inOrder(ReleaseOrder.Score).first().guid)
        assertEquals("z", (listOf(rejected) + r).inOrder(ReleaseOrder.Rejections).last().guid)
        assertEquals("Downloading 25%", ArrQueueItem(1, status = "downloading", size = 100.0, sizeleft = 75.0).says(Kind.Sonarr))
    }

    @Test fun extraHeadersGoOnlyAway() = runBlocking {
        val c = Connection("", "", "secret", headers = parseHeaders("CF-Access-Client-Id: abc\n\n CF-Access-Client-Secret:  x:y "))
        assertEquals(mapOf("CF-Access-Client-Id" to "abc", "CF-Access-Client-Secret" to "x:y"), c.headers)
        assertFalse("secret" in "$c" || "abc" in "$c")
        for (bad in listOf("no colon", "A B: c", "X:", "Cookie: a", "x-api-key: b", "X: caf\u00e9")) assertThrows(bad, AddressProblem::class.java) { parseHeaders(bad) }
        for ((home, away) in listOf(true to false, false to true)) server(hello, ok("""{"items":[]}""")).use { s ->
            val at = s.url("/").toString()
            Api(c.copy(home = if (home) at else "", away = if (away) at else ""), requireHttpsAway = false).queue()
            repeat(2) { assertEquals(if (away) "abc" else null, s.takeRequest().headers["CF-Access-Client-Id"]) }
        }
    }

    @Test fun onlyWhatWasNeverSentIsKeptAndPartialRefusalsArePreserved() = runBlocking {
        val p = Parcel(Kind.NZBduck, files = listOf(Taken("a.nzb", byteArrayOf(1)), Taken("b.nzb", byteArrayOf(2))))
        // Nobody there: everything is kept.
        val gone = server().let { s -> s.url("/").toString().also { s.close() } }
        try { Api(Connection(gone, "", "k")).deliver(p); fail() } catch (e: Undelivered) { assertEquals(2, e.rest.files.size) }
        // The reply was lost after sending: it may have worked, so it is not kept.
        server(hello, MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build()).use { s ->
            try { Api(Connection(s.url("/").toString(), "", "k")).deliver(p); fail() } catch (e: Unreachable) { assertFalse(e is NotReached) }
        }
        // First file refused, second hits NotReached: partialError is preserved alongside remaining files.
        server(hello, ok("""{"items":[]}"""), MockResponse(code = 400, body = """{"error":"bad nzb"}""")).let { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"))
            api.queue() // prime route
            try {
                api.deliver(p.with(p.files.take(1)))
                fail()
            } catch (e: Refused) {
                assertTrue(e.message.orEmpty().contains("Bad nzb"))
            }
            s.close()
            try { api.deliver(p.with(p.files.drop(1))); fail() } catch (e: Undelivered) { assertEquals("b.nzb", e.rest.files.single().name) }
            val u = Undelivered(p.with(p.files.drop(1)), "1 file refused (Bad nzb). Remaining items saved.")
            assertTrue("Bad nzb" in u.partialError)
        }
    }

    @Test fun outboxSurvivesRestartAndProtectsFreshOrTransientDirs() {
        val dir = java.nio.file.Files.createTempDirectory("outbox").toFile()
        try {
            fun box() = Outbox(dir, { it.reversed() }, { it.reversed() })
            box().add(Parcel(Kind.QBittorrent, files = listOf(Taken("a.torrent", byteArrayOf(1, 2))), category = "tv", tags = setOf("x"), paused = true))
            val oldTime = System.currentTimeMillis() - 120_000L
            val stalePart = java.io.File(dir, "9.part").apply { mkdirs(); setLastModified(oldTime) }
            val staleNoNote = java.io.File(dir, "8").apply { mkdirs(); setLastModified(oldTime) }
            val freshPart = java.io.File(dir, "10.part").apply { mkdirs() }

            val k = box().all().single()
            // Stale incomplete dirs reaped; fresh .part dir preserved to avoid startup deletion race.
            assertFalse(stalePart.exists())
            assertFalse(staleNoNote.exists())
            assertTrue(freshPart.exists())

            assertEquals("a.torrent|tv|[x]|true", k.parcel.run { "${files[0].name}|$category|$tags|$paused" }); assertArrayEquals(byteArrayOf(1, 2), k.parcel.files[0].data)
            box().sending(k); assertTrue("Check whether" in box().all().single().why)
            box().mark(k, "No"); assertEquals("No", box().all().single().why)

            // Transient Keystore ProviderException leaves parcel intact on disk.
            val transientBox = Outbox(dir, { it }, { throw ProviderException("TEE busy") })
            assertTrue(transientBox.all().isEmpty())
            assertEquals(1, box().all().size)

            // Permanent AEADBadTagException cleans up corrupted dir.
            val corruptBox = Outbox(dir, { it }, { throw AEADBadTagException("tampered") })
            assertTrue(corruptBox.all().isEmpty())
            assertTrue(box().all().isEmpty())

            freshPart.deleteRecursively()
            assertEquals(0, dir.list()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun backupsNeedPasswordValidateFieldsAndRedactToString() {
        val b = Backup(
            mapOf(Kind.Sonarr to Connection("192.168.1.10:8989", "", "secret", headers = mapOf("A" to "b"))),
            "0123456789abcdef0123456789abcdef", "dark", "Usenet", setOf("Space"),
            LayoutPrefs(rows = listOf("Coming up", "Status"), compact = true, month = true, tabs = listOf("Usenet", "Torrents", "Home"), swipe = false),
            WidgetPrefs(upcomingKind = "shows", upcomingDays = 7, upcomingTitles = true, upcomingPosters = false, downloadDetails = true),
            setOf("1:100"),
            AbookConfig("https://abook.link/", "abook_secretKey", "audio"),
        )
        assertFalse("secret" in b.toString())
        assertFalse("0123456789abcdef" in b.toString())
        assertFalse("abook_secretKey" in b.toString())
        validateBackupData(b)

        val data = b.lock("correct horse")
        assertFalse("secret" in String(data, Charsets.ISO_8859_1))
        assertEquals(b, openBackup(data, "correct horse"))
        assertThrows(IllegalArgumentException::class.java) { openBackup(data, "wrong horse") }
        assertThrows(IllegalArgumentException::class.java) { openBackup(data.also { it[data.size - 1] = (it[data.size - 1] + 1).toByte() }, "correct horse") }
        assertThrows(IllegalArgumentException::class.java) { openBackup("<nzb".toByteArray(), "x") }

        // Strict validation blocks malformed backups before Store mutation.
        assertThrows(AddressProblem::class.java) { validateBackupData(Backup(mapOf(Kind.Sonarr to Connection("", "", "k")))) }
        assertThrows(AddressProblem::class.java) { validateBackupData(Backup(mapOf(Kind.Sonarr to Connection("", "http://192.168.1.5:8989", "k")))) }
        assertThrows(AddressProblem::class.java) { validateBackupData(Backup(mapOf(Kind.Sonarr to Connection("192.168.1.5:8989", "", "k", headers = mapOf("Cookie" to "bad"))))) }
        assertThrows(IllegalArgumentException::class.java) { validateBackupData(Backup(mapOf(Kind.Sonarr to Connection("192.168.1.5:8989", "", "bad\nkey")))) }
        assertThrows(IllegalArgumentException::class.java) { validateBackupData(Backup(tmdb = "too-short")) }
        assertThrows(IllegalArgumentException::class.java) { validateBackupData(Backup(abook = AbookConfig("http://abook.link/", "abook_valid123"))) }

        // Older backups without layout, widgets or archived decode with defaults and legacy tab names migrate cleanly.
        val legacy = json.decodeFromString<Backup>("""{"theme":"dark","firstTab":"Now"}""")
        assertEquals(LayoutPrefs(), legacy.layout)
        assertEquals(WidgetPrefs(), legacy.widgets)
        assertEquals("Usenet", normalizeTabName(legacy.firstTab))
        assertEquals("Usenet", normalizeTabName("Activity"))
        assertEquals("Torrents", normalizeTabName("Torrents"))
        // Every tab an older build could have saved still leads somewhere.
        listOf("Home", "Usenet", "Torrents", "Library", "Services").forEach { Tab.valueOf(normalizeTabName(it)) }
        assertEquals(
            listOf("Settings", "Home", "Usenet", "Torrents"),
            Tab.entries.map { it.name }.orderedBy(listOf("Services", "Library", "Home").map(::normalizeTabName)),
        )
        assertEquals(listOf("Genres", "Banner", LIBRARY, "Space"), listOf("Genres", "Banner", "Space").withLibrary())
        assertEquals(listOf(LIBRARY, "Space"), listOf("Space").withLibrary())
        assertEquals(listOf("Space", LIBRARY), listOf("Space", LIBRARY).withLibrary())
        assertEquals(emptyList<String>(), emptyList<String>().withLibrary())
        assertTrue(legacy.archived.isEmpty())
    }

    @Test fun orderedByNormalizesSavedOrder() {
        val defaults = listOf("Status", "Banner", "Coming up", "Space")
        assertEquals(listOf("Space", "Status", "Banner", "Coming up"), defaults.orderedBy(listOf("Space", "Removed", "Status", "Space")))
        assertEquals(defaults, defaults.orderedBy(emptyList()))
    }

    @Test fun linksAreNamedWithoutTheirKeys() {
        assertEquals("Big Buck Bunny", linkName("magnet:?xt=urn:btih:dd&dn=Big+Buck%20Bunny&tr=x"))
        assertEquals("A magnet link", linkName("magnet:?xt=urn:btih:dd"))
        assertEquals("a b.nzb", linkName("https://x.example/get/a%20b.nzb?apikey=secret"))
        assertEquals("A link", linkName("https://x.example/api?t=get&apikey=secret"))
    }

    @Test fun downloadWidgetShowsActiveRowsDisablesPauseWhenLockedAndFallsBackToTorrents() {
        assertEquals("All done" to "Nothing in the queue", summary(Queue(), emptyList()))
        assertEquals("Paused", summary(Queue(paused = true, items = listOf(QueueItem(1, "tv", "Sintel.2010", "waiting"))), emptyList()).first)
        val (big, small) = summary(null, listOf(Torrent("a", "Sintel", "downloading", dlspeed = 2_000_000, left = 5_000_000), Torrent("b", "x", "stoppedDL")))
        assertTrue(big, big.endsWith("/s")); assertTrue(small, small.startsWith("1 item,")); assertFalse("Sintel" in small)

        val q = Queue(speed = 1_500_000, items = listOf(QueueItem(1, "tv", "North.Cape.S01E01", "downloading", percentage = 42.0, etaSeconds = 90)))
        val tor = listOf(Torrent("a", "Sunfield.2026", "error", progress = 0.5))
        val rich = downloadWidgetState(q, tor, WidgetPrefs(), locked = false, connected = true, answered = true)
        assertEquals(2, rich.rows.size)
        assertEquals("North Cape", rich.rows[0].title)
        assertEquals(42, rich.rows[0].percent)
        assertEquals("duck://usenet", rich.rows[0].link)
        assertEquals("Sunfield", rich.rows[1].title)
        assertTrue(rich.rows[1].bad)
        assertEquals("duck://torrents", rich.rows[1].link)
        assertTrue(rich.canTogglePause)
        assertTrue(rich.extra, "1 needs attention" in rich.extra)
        assertTrue(rich.extra, "Usenet" in rich.extra)

        // When locked, both titles AND unauthenticated home-screen pause control are disabled.
        val hidden = downloadWidgetState(q, tor, WidgetPrefs(), locked = true, connected = true, answered = true)
        assertFalse(hidden.canTogglePause)
        assertFalse(hidden.rows.any { "North Cape" in it.title || "Sunfield" in it.title })

        // Dual-downloader fallback: idle NZBduck + active qBittorrent exposes torrent pause control.
        val dualTor = downloadWidgetState(
            Queue(paused = false, items = emptyList()),
            listOf(Torrent("h1", "Active.2026", "downloading", progress = 0.3, dlspeed = 500_000)),
            WidgetPrefs(),
            locked = false,
            connected = true,
            answered = true,
        )
        assertTrue(dualTor.canTogglePause)
        assertFalse(dualTor.paused)
    }

    @Test fun upcomingWidgetShowsRichItemsByDefaultAndRedactsWhenLocked() {
        val today = LocalDate.of(2026, 12, 31)
        val items = listOf(
            Dated(today, Place.OfTitle(Kind.Sonarr, 4), "North Cape", "S01E03  Dawn", at = "9:00 PM"),
            Dated(today.plusDays(1), Place.OfTitle(Kind.Radarr, 5), "Sunfield", "Digital", state = "On disk"),
            Dated(today.plusDays(9), Place.OfTitle(Kind.Sonarr, 6), "Far Out", "S01E01  Later", at = "8:00 PM"),
        )
        val standard = upcomingSummary(items, today, WidgetPrefs(), locked = false, connected = true, answered = true)
        assertEquals("Coming up", standard.headline)
        assertEquals("3 · 14d", standard.countLabel)
        assertTrue(standard.showPosters)
        assertEquals("North Cape", standard.compactTitle)
        assertEquals(3, standard.rows.size)
        assertEquals("North Cape", standard.rows[0].title)
        assertEquals("S01E03 · Dawn", standard.rows[0].subtitle)
        assertEquals("Today · 9:00 PM", standard.rows[0].whenText)
        assertEquals("Today", standard.rows[0].badge)
        assertEquals("duck://sonarr/4", standard.rows[0].link)
        assertEquals("Digital release", standard.rows[1].subtitle)
        assertEquals("On disk", standard.rows[1].badge)
        assertEquals("good", standard.rows[1].badgeTone)
        assertEquals("duck://radarr/5", standard.rows[1].link)

        val week = upcomingSummary(items, today, WidgetPrefs(upcomingDays = 7), locked = false, connected = true, answered = true)
        assertEquals(2, week.rows.size)
        assertEquals("2 · 7d", week.countLabel)

        val lockedState = upcomingSummary(items, today, WidgetPrefs(), locked = true, connected = true, answered = true)
        assertEquals("Titles hidden while locked", lockedState.footer)
        assertFalse(lockedState.showPosters)
        assertFalse(lockedState.rows.any { "North Cape" in it.title || "Sunfield" in it.title })

        val optedOut = upcomingSummary(items, today, WidgetPrefs(upcomingTitles = false), locked = false, connected = true, answered = true)
        assertFalse(optedOut.showPosters)
        assertFalse(optedOut.rows.any { "North Cape" in it.title })

        val moviesOnly = upcomingSummary(items, today, WidgetPrefs(upcomingKind = "movies"), locked = false, connected = true, answered = true)
        assertEquals(1, moviesOnly.rows.size)
        assertEquals("Sunfield", moviesOnly.rows.single().title)

        val offline = upcomingSummary(items, today, WidgetPrefs(), locked = false, connected = true, answered = false)
        assertEquals("No answer", offline.compactTitle)
        assertTrue(offline.rows.isEmpty())
    }

    @Test fun alertsSeedDedupRouteArrivingAndProtectLockScreen() {
        val prefs = NotifyPrefs(enabled = true, minutes = 15, finished = true, failed = true, attention = true)
        val h0 = HistoryItem(1, "tv", "North.Cape.S01E01", "completed", completedAt = 100)
        val h0Claimed = h0.copy(state = "claimed")
        val h1Failed = HistoryItem(2, "tv", "Summit.S01E02", "failed", completedAt = 200, reason = "missing articles")

        val (seeded, first) = diffAlerts(AlertMemory(), nzbAlerts(null, listOf(h0), prefs, locked = false))
        assertTrue(seeded.seeded)
        assertTrue(first.isEmpty())

        val (afterClaim, second) = diffAlerts(seeded, nzbAlerts(null, listOf(h0Claimed), prefs, locked = false))
        assertTrue(second.isEmpty())

        val (afterFail, third) = diffAlerts(afterClaim, nzbAlerts(null, listOf(h0Claimed, h1Failed), prefs, locked = false))
        assertEquals(1, third.size)
        assertEquals("duck://activity", third.single().link)
        assertFalse("Summit" in third.single().publicBody)

        val (_, fourth) = diffAlerts(afterFail, nzbAlerts(null, listOf(h0Claimed, h1Failed), prefs, locked = false))
        assertTrue(fourth.isEmpty())

        // Stuck Sonarr/Radarr alerts deep-link to Library -> On the way (duck://arriving).
        val stuckAlert = arrAlerts(Kind.Sonarr, listOf(ArrQueueItem(3, "Secret.Show.S01E01", downloadId = "d1", trackedDownloadStatus = "warning")), prefs, locked = true)
        assertEquals("duck://arriving", stuckAlert.single().link)

        val lockedAlerts = nzbAlerts(Queue(items = listOf(QueueItem(9, "tv", "Secret.Show.S01E01", "held", passwordUntil = 55))), listOf(h1Failed), prefs, locked = true) +
            stuckAlert +
            torrentAlerts(listOf(Torrent("h1", "Secret.Film.2026", "error", progress = 0.5)), prefs, locked = true)
        assertTrue(lockedAlerts.size == 4)
        assertFalse(lockedAlerts.any { "Secret" in it.title || "Secret" in it.body || "Secret" in it.publicBody || "Summit" in it.title })

        val burst = summarizeAlerts(
            nzbAlerts(null, listOf(h0, h0.copy(id = 3, name = "Other.2026", completedAt = 105), h1Failed), prefs, locked = false),
        )
        assertEquals(2, burst.size)
        assertTrue(burst.any { it.channel == CHANNEL_DOWNLOADS && it.title == "2 downloads finished" })
        assertTrue(burst.any { it.channel == CHANNEL_ATTENTION })
    }

    @Test fun deepLinksUseStrictWhitelist() {
        assertEquals(DeepLink.OpenTab(Tab.Home), parseDeepLink("duck://home"))
        assertEquals(DeepLink.OpenTab(Tab.Usenet), parseDeepLink("DUCK://NOW"))
        assertEquals(DeepLink.OpenTab(Tab.Usenet, usenetSection = USENET_QUEUE), parseDeepLink("duck://usenet"))
        assertEquals(DeepLink.OpenTab(Tab.Usenet, usenetSection = USENET_HISTORY), parseDeepLink("duck://activity"))
        assertEquals(DeepLink.OpenTab(Tab.Torrents), parseDeepLink("duck://torrents"))
        assertEquals(DeepLink.OpenLibrary(), parseDeepLink("duck://library"))
        assertEquals(DeepLink.OpenLibrary(COMING), parseDeepLink("duck://calendar"))
        assertEquals(DeepLink.OpenLibrary("On the way"), parseDeepLink("duck://arriving"))
        assertEquals(DeepLink.OpenLibrary(Kind.Sonarr.many), parseDeepLink("duck://shows"))
        assertEquals(DeepLink.OpenLibrary(Kind.Radarr.many), parseDeepLink("duck://movies"))
        assertEquals(DeepLink.OpenTab(Tab.Settings), parseDeepLink("duck://services"))
        assertEquals(DeepLink.OpenTab(Tab.Settings), parseDeepLink("duck://settings"))
        assertEquals(DeepLink.OpenTitle(Kind.Sonarr, 4), parseDeepLink("duck://sonarr/4"))
        assertEquals(DeepLink.OpenTitle(Kind.Radarr, 42), parseDeepLink("duck://radarr/42"))
        assertEquals(DeepLink.OpenAdd(Kind.Sonarr), parseDeepLink("duck://add/show"))
        assertEquals(DeepLink.OpenAdd(Kind.Radarr), parseDeepLink("duck://add/movie"))

        val rejected = listOf(
            null, "", "https://home", "duck:home", "duck://unknown", "duck://home/extra",
            "duck://calendar?x=1", "duck://calendar#top", "duck://user@home", "duck://home:80",
            "duck://sonarr", "duck://sonarr/0", "duck://sonarr/-1", "duck://sonarr/04",
            "duck://sonarr/abc", "duck://sonarr/99999999999999999999", "duck://sonarr/4/delete",
            "duck://sonarr/%34", "duck://radarr/4/", "duck://add/other", "duck://add",
        )
        rejected.forEach { assertNull("Should reject: $it", parseDeepLink(it)) }
    }

    @Test fun localHistoryArchivingFiltersWithoutDeleting() {
        val a = HistoryItem(1, "tv", "North.Cape.S01E01", "completed", completedAt = 100)
        val b = HistoryItem(2, "tv", "Summit.S01E01", "failed", completedAt = 200)
        val c = HistoryItem(3, "movies", "Sunfield.2026", "completed", completedAt = 300)
        val all = listOf(a, b, c)
        val archived = setOf(b.archiveKey(), c.archiveKey())
        assertEquals(listOf(a), filterHistory(all, archived, "All", ""))
        assertTrue(filterHistory(all, archived, "Failed", "").isEmpty())
        assertEquals(listOf(b, c), filterHistory(all, archived, "Archived", ""))
        assertEquals(listOf(c), filterHistory(all, archived, "Archived", "sunfield"))
        assertEquals(listOf(b.copy(completedAt = 201)), filterHistory(listOf(b.copy(completedAt = 201)), archived, "Failed", ""))
    }

    @Test fun filtersAndSortsTorrentsByStatus() {
        val dl = Torrent("1", "North.Cape", "downloading", "tv", "hd", 0.4, dlspeed = 500, size = 100)
        val seed = Torrent("2", "Sunfield", "uploading", "movies", "4k", 1.0, upspeed = 900, size = 300, ratio = 2.5)
        val paused = Torrent("3", "Archive", "stoppedDL", "tv", "", 0.2, size = 200)
        val doneStopped = Torrent("4", "Classic", "stoppedUP", "movies", "", 1.0, size = 50, ratio = 1.0)
        val err = Torrent("5", "Broken.Item", "error", "tv", "", 0.1, size = 10)
        val all = listOf(dl, seed, paused, doneStopped, err)
        assertEquals(listOf("1"), filterTorrents(all, "Downloading", "", "", "Newest").map { it.hash })
        assertEquals(listOf("2"), filterTorrents(all, "Seeding", "", "", "Newest").map { it.hash })
        assertEquals(listOf("2", "4"), filterTorrents(all, "Finished", "", "", "Newest").map { it.hash })
        assertEquals(listOf("3", "4"), filterTorrents(all, "Paused", "", "", "Newest").map { it.hash })
        assertEquals(listOf("5"), filterTorrents(all, "Broken", "", "", "Newest").map { it.hash })
        assertEquals(listOf("2"), filterTorrents(all, "All", "4k", "sun", "Newest").map { it.hash })
        assertEquals(listOf("2", "3", "1", "4", "5"), filterTorrents(all, "All", "", "", "Largest").map { it.hash })
    }

    @Test fun importsSendQualityBackUntouched() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("""[{"path":"/d/a.mkv","folderName":"a","size":5,"quality":{"quality":{"id":3,"odd":1},"revision":{"version":1}},"languages":[{"id":1}],"downloadId":"X","rejections":[{"reason":"Unknown"}]}]"""), ok("""{"status":"OK"}"""), ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr)
            api.importByHand(listOf(Placed(api.candidates("X").single(), 7, listOf(8, 9))))
            s.takeRequest(); s.takeRequest(); var sent = s.takeRequest(); if (sent.method == "GET") sent = s.takeRequest()
            val text = sent.body!!.utf8()
            for (part in listOf("\"name\":\"ManualImport\"", "\"seriesId\":7", "\"episodeIds\":[8,9]", "\"odd\":1", "\"downloadId\":\"X\"")) assertTrue(part, part in text)
        }
    }
}
