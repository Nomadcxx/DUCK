package io.github.nomadcxx.duck

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private fun name(s: String) = ReleaseName.parse(s).let { "${it.title}|${it.detail}|${it.quality}" }

    @Test fun releaseNames() {
        assertEquals("Sintel|S02E07|2160p", name("Sintel.S02E07.The.Dragons.Keeper.2160p.WEB-DL-DEMO"))
        assertEquals("Sintel|S02E07E08|1080p", name("Sintel.S02E07E08.1080p.WEB"))
        assertEquals("Sintel|S02|1080p", name("Sintel S02 1080p"))
        assertEquals("Big Buck Bunny|2026|2160p", name("Big.Buck.Bunny.2026.2160p.UHD.nzb"))
        assertEquals("Bunny 2049|2017|1080p", name("Bunny.2049.2017.1080p.BluRay"))
        assertEquals("1984|1984|720p", name("1984.1984.720p"))
        assertEquals("Late Duck|2026-12-30|1080p", name("Late.Duck.2026.12.30.1080p"))
        assertEquals("Author - A Book, Vol. 2||", name("Author - A Book, Vol. 2"))
        assertEquals("a81f0c||", name("a81f0c"))
        assertTrue(ReleaseName.parse("...").title.isNotEmpty())
    }

    @Test fun addressesProtectTheKey() {
        assertEquals("http://192.168.1.10:8080/", parseAddress("192.168.1.10:8080").toString())
        assertEquals("https://duck.example.com/", parseAddress("duck.example.com/").toString())
        assertNull(parseAddress("  "))
        for (bad in listOf("http://duck.example.com", "http://8.8.8.8", "http://172.32.0.1", "https://u:p@duck.example.com", "https://duck.example.com/?a=1", "ftp://192.168.1.10", "http://fda.example.com"))
            assertThrows(bad, AddressProblem::class.java) { parseAddress(bad) }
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
                val api = Api(Connection(router.url("/").toString(), away.url("/").toString(), "secret"))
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

    @Test fun signsInOnceAndKeepsTheSession() = runBlocking {
        val login = MockResponse.Builder().code(204).addHeader("Set-Cookie", "QBT_SID_1=abc; HttpOnly; path=/").build()
        server(MockResponse(code = 403, body = "Forbidden"), MockResponse(code = 403, body = "Forbidden"), login, ok("v5.3.1"), ok("[]")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "p&w", "me"), Kind.QBittorrent)
            assertEquals("v5.3.1", api.version())
            api.torrents("downloading")
            s.takeRequest(); assertNull(s.takeRequest().headers["Cookie"])
            assertEquals("username=me&password=p%26w", s.takeRequest().body!!.utf8())
            repeat(2) { assertEquals("QBT_SID_1=abc", s.takeRequest().headers["Cookie"]) }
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

    @Test fun changesOnlyTheSeasonAskedFor() = runBlocking {
        val show = """{"id":5,"path":"/tv/A","odd":{"kept":1},"seasons":[{"seasonNumber":1,"monitored":true,"x":2},{"seasonNumber":2,"monitored":true}]}"""
        server(ok("""{"status":"OK"}"""), ok(show), ok("{}")).use { s ->
            Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr).monitorSeason(5, 1, false)
            repeat(2) { s.takeRequest() }
            assertEquals(show.replaceFirst("\"monitored\":true", "\"monitored\":false"), s.takeRequest().body!!.utf8())
        }
    }

    @Test fun addingSendsTheWholeLookupBackWithTheChoices() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("""[{"title":"A","tvdbId":9,"odd":true},{"title":"B","tvdbId":"not a number"}]"""), ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Sonarr)
            api.addTitle(api.find("a b&c").single(), 4, "/tv", false)
            s.takeRequest(); assertEquals("a b&c", s.takeRequest().url.queryParameter("term"))
            val sent = s.takeRequest().body!!.utf8()
            for (part in listOf("\"odd\":true", "\"qualityProfileId\":4", "\"rootFolderPath\":\"/tv\"", "\"searchForMissingEpisodes\":false")) assertTrue(part, part in sent)
        }
    }

    @Test fun sortsShowsIntoNewAndPopular() {
        fun e(id: Long, weight: Int, began: String, type: String = "Scripted") = MazeEpisode(MazeShow(id, "S$id", type, premiered = began, weight = weight, summary = "<p>A &amp; B</p>", image = MazeImage("http://i/x"), externals = MazeIds(id)))
        val today = java.time.LocalDate.of(2026, 12, 31)
        val rows = shelves(listOf(e(1, 5, "2026-12-01"), e(2, 9, "2010-01-01"), e(2, 9, "2010-01-01"), e(3, 99, "2026-12-20", "News"), e(4, 7, "2026-12-20")), today)
        assertEquals(listOf(4L, 1L), rows[0].picks.map { it.tvdb }); assertEquals(listOf(2L), rows[1].picks.map { it.tvdb })
        assertEquals("A & B", rows[1].picks[0].overview); assertEquals("https://i/x", rows[1].picks[0].poster)
    }

    @Test fun wordsForTheLibrary() {
        val movie = Title(monitored = true, isAvailable = true)
        assertEquals("Missing", movie.says(Kind.Radarr)); assertTrue(movie.wanting(Kind.Radarr)); assertEquals("Not out yet", movie.copy(isAvailable = false).says(Kind.Radarr))
        assertEquals("2 missing", Title(monitored = true, statistics = Statistics(3, 5)).says(Kind.Sonarr))
        assertEquals("Paused at 50%", Torrent("a", state = "stoppedDL", progress = .5).says()); assertEquals("Finished", Torrent("a", state = "pausedUP", progress = 1.0).says())
        val d = java.time.LocalDate.of(2026, 12, 1)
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

    @Test fun knowsWhatALinkIs() {
        assertTrue(Incoming("https://x/y.torrent?k=1").torrent); assertTrue(Incoming("MAGNET:?xt=1").torrent); assertFalse(Incoming("https://x/y.nzb").torrent)
    }

    @Test fun addsWithTheLessCommonChoices() = runBlocking {
        server(ok("""{"status":"OK"}"""), ok("""[{"title":"A","tmdbId":9}]"""), ok("{}")).use { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"), Kind.Radarr)
            api.addTitle(api.find("a").single(), 1, "/m", true, Extras("none", available = "announced", tags = setOf(3)))
            val sent = generateSequence { s.takeRequest() }.first { it.method == "POST" }.body!!.utf8()
            for (part in listOf("\"monitored\":false", "\"minimumAvailability\":\"announced\"", "\"tags\":[3]", "\"monitor\":\"none\"")) assertTrue(part, part in sent)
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

    @Test fun sortsAndReadsSpeeds() {
        assertEquals(12_582_912L, speedFrom("12")); assertEquals(1_572_864L, speedFrom("1,5")); assertNull(speedFrom("fast")); assertNull(speedFrom("-1")); assertEquals(0L, speedFrom("0"))
        val a = Title(1, "A", added = "2026-01-01", year = 2000, statistics = Statistics(sizeOnDisk = 5)); val b = Title(2, "B", added = "2026-02-01", year = 1990, nextAiring = "2027-01-01T00:00:00Z")
        assertEquals(listOf(2L, 1L), listOf(a, b).inOrder(TitleOrder.Added).map { it.id }); assertEquals(listOf(1L, 2L), listOf(b, a).inOrder(TitleOrder.Size).map { it.id })
        assertEquals(listOf(2L, 1L), listOf(a, b).inOrder(TitleOrder.Next).map { it.id })
        val r = listOf(Release("x", 1, qualityWeight = 1, seeders = 9), Release("y", 1, qualityWeight = 5))
        assertEquals("y", r.inOrder(ReleaseOrder.Quality)[0].guid); assertEquals("x", r.inOrder(ReleaseOrder.Seeders)[0].guid)
        assertEquals("Downloading 25%", ArrQueueItem(1, status = "downloading", size = 100.0, sizeleft = 75.0).says(Kind.Sonarr))
    }

    @Test fun extraHeadersGoOnlyAway() = runBlocking {
        val c = Connection("", "", "secret", headers = parseHeaders("CF-Access-Client-Id: abc\n\n CF-Access-Client-Secret:  x:y "))
        assertEquals(mapOf("CF-Access-Client-Id" to "abc", "CF-Access-Client-Secret" to "x:y"), c.headers)
        assertFalse("secret" in "$c" || "abc" in "$c")
        for (bad in listOf("no colon", "A B: c", "X:", "Cookie: a", "x-api-key: b", "X: caf\u00e9")) assertThrows(bad, AddressProblem::class.java) { parseHeaders(bad) }
        for ((home, away) in listOf(true to false, false to true)) server(hello, ok("""{"items":[]}""")).use { s ->
            val at = s.url("/").toString()
            Api(c.copy(home = if (home) at else "", away = if (away) at else "")).queue()
            repeat(2) { assertEquals(if (away) "abc" else null, s.takeRequest().headers["CF-Access-Client-Id"]) }
        }
    }

    @Test fun onlyWhatWasNeverSentIsKept() = runBlocking {
        val p = Parcel(Kind.NZBduck, files = listOf(Taken("a.nzb", byteArrayOf(1)), Taken("b.nzb", byteArrayOf(2))))
        // Nobody there: everything is kept.
        val gone = server().let { s -> s.url("/").toString().also { s.close() } }
        try { Api(Connection(gone, "", "k")).deliver(p); fail() } catch (e: Undelivered) { assertEquals(2, e.rest.files.size) }
        // The reply was lost after sending: it may have worked, so it is not kept.
        server(hello, MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build()).use { s ->
            try { Api(Connection(s.url("/").toString(), "", "k")).deliver(p); fail() } catch (e: Unreachable) { assertFalse(e is NotReached) }
        }
        // Gone after the first file: only the second is kept.
        server(hello, ok("{}")).let { s ->
            val api = Api(Connection(s.url("/").toString(), "", "k"))
            api.deliver(p.with(p.files.take(1))); s.close()
            try { api.deliver(p.with(p.files.drop(1))); fail() } catch (e: Undelivered) { assertEquals("b.nzb", e.rest.files.single().name) }
        }
    }

    @Test fun outboxSurvivesARestart() {
        val dir = java.nio.file.Files.createTempDirectory("outbox").toFile()
        try {
            fun box() = Outbox(dir, { it.reversed() }, { it.reversed() })
            box().add(Parcel(Kind.QBittorrent, files = listOf(Taken("a.torrent", byteArrayOf(1, 2))), category = "tv", tags = setOf("x"), paused = true))
            java.io.File(dir, "9.part").mkdirs(); java.io.File(dir, "8").mkdirs()
            val k = box().all().single()
            assertEquals("a.torrent|tv|[x]|true", k.parcel.run { "${files[0].name}|$category|$tags|$paused" }); assertArrayEquals(byteArrayOf(1, 2), k.parcel.files[0].data)
            box().sending(k); assertTrue("Check whether" in box().all().single().why)
            box().mark(k, "No"); assertEquals("No", box().all().single().why)
            box().drop(k); assertTrue(box().all().isEmpty()); assertEquals(0, dir.list()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun backupsNeedTheirPassword() {
        val b = Backup(mapOf(Kind.Sonarr to Connection("192.168.1.10:8989", "", "secret", headers = mapOf("A" to "b"))), "t", "dark", "Now", setOf("Space"))
        val data = b.lock("correct horse")
        assertFalse("secret" in String(data, Charsets.ISO_8859_1))
        assertEquals(b, openBackup(data, "correct horse"))
        assertThrows(IllegalArgumentException::class.java) { openBackup(data, "wrong horse") }
        assertThrows(IllegalArgumentException::class.java) { openBackup(data.also { it[data.size - 1] = (it[data.size - 1] + 1).toByte() }, "correct horse") }
        assertThrows(IllegalArgumentException::class.java) { openBackup("<nzb".toByteArray(), "x") }
    }

    @Test fun linksAreNamedWithoutTheirKeys() {
        assertEquals("Big Buck Bunny", linkName("magnet:?xt=urn:btih:dd&dn=Big+Buck%20Bunny&tr=x"))
        assertEquals("A magnet link", linkName("magnet:?xt=urn:btih:dd"))
        assertEquals("a b.nzb", linkName("https://x.example/get/a%20b.nzb?apikey=secret"))
        assertEquals("A link", linkName("https://x.example/api?t=get&apikey=secret"))
    }

    @Test fun widgetSaysNoTitles() {
        assertEquals("All done" to "Nothing in the queue", summary(Queue(), emptyList()))
        assertEquals("Paused", summary(Queue(paused = true, items = listOf(QueueItem(1, "Sintel.2010", "waiting"))), emptyList()).first)
        val (big, small) = summary(null, listOf(Torrent("a", "Sintel", "downloading", dlspeed = 2_000_000, left = 5_000_000), Torrent("b", "x", "stoppedDL")))
        assertTrue(big, big.endsWith("/s")); assertTrue(small, small.startsWith("1 item,")); assertFalse("Sintel" in small)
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
