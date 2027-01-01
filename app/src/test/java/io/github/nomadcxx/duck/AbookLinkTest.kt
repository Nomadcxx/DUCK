package io.github.nomadcxx.duck

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64

class AbookLinkTest {
    private val sampleCode = "VC9M5X0VaASPeK2I8"
    private val sampleNzb =
        """<?xml version="1.0" encoding="iso-8859-1" ?><!DOCTYPE nzb PUBLIC "-//newzBin//DTD NZB 1.0//EN" "http://www.newzbin.com/DTD/nzb/nzb-1.0.dtd"><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"><file poster="p" date="1" subject="[1/2] &quot;VC9M5X0VaASPeK2I8.par2&quot; (1/1)"><groups><group>alt.binaries.mp3.abooks</group></groups><segments><segment bytes="42" number="1">a@b</segment></segments></file></nzb>"""

    @Test fun abookClientRejectsBadKeysRemoteHttpAndRedactsSecrets() {
        for (badKey in listOf("wrong-secret", "abook_", "abook_bad\nkey", "abook_caf\u00e9", "abook_has space")) {
            try {
                AbookClient("https://abook.link/", badKey, paceMillis = 0)
                fail("Expected Refused for $badKey")
            } catch (e: Refused) {
                if (badKey != "abook_") assertFalse(e.message.orEmpty().contains(badKey))
            }
        }
        try {
            AbookClient("http://abook.link/", "abook_VALID123", paceMillis = 0)
            fail("Expected Refused for remote plain HTTP")
        } catch (e: Refused) {
            assertTrue(e.message.orEmpty().contains("https://"))
        }

        val cfg = AbookConfig("https://abook.link/", "abook_TOPSECRET", "audio", "ku", "kpSecret", "eu", "epSecret")
        val cfgStr = cfg.toString()
        assertFalse("TOPSECRET" in cfgStr)
        assertFalse("kpSecret" in cfgStr)
        assertFalse("epSecret" in cfgStr)

        val unlock = AbookUnlock("42", "99", "SECRET_SEARCH_STR", "ARCHIVE_PASS_99", true)
        val unlockStr = unlock.toString()
        assertFalse("SECRET_SEARCH_STR" in unlockStr)
        assertFalse("ARCHIVE_PASS_99" in unlockStr)
    }

    @Test fun abookClientCapabilitiesSearchLatestDetailsAndUnlock() = runBlocking {
        val srv = MockWebServer()
        srv.start()
        val origin = srv.url("/").toString().trimEnd('/')
        var gotSearchQ = ""
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.headers["Authorization"] != "Bearer abook_TESTKEY") {
                    return MockResponse(code = 401, body = """{"error":{"code":"invalid_key"}}""")
                }
                val path = request.url.encodedPath
                return when {
                    path == "/api/abook/v1/capabilities" ->
                        MockResponse(body = """{"scopes":["catalogue:read","releases:unlock"]}""")
                    path == "/api/abook/v1/books" && request.url.queryParameter("q") != null -> {
                        gotSearchQ = request.url.queryParameter("q").orEmpty()
                        MockResponse(body = """{"items":[{"id":"108042","url":"https://evil.example/d/108042","subject":"Jules Verne - 20,000 Leagues","createdAt":"2026-12-01T10:00:00Z","board":{"slug":"history-34","name":"History"},"book":{"author":"Jules Verne","format":"m4b"}}],"nextBefore":null}""")
                    }
                    path == "/api/abook/v1/books" && request.url.queryParameter("board") == "science-fiction-7" ->
                        MockResponse(body = """{"items":[{"id":"42","subject":"Amber Station","board":{"slug":"science-fiction-7","name":"Sci-Fi"},"book":{"author":"A. Author"}}],"nextBefore":"42"}""")
                    path == "/api/abook/v1/books/42" ->
                        MockResponse(body = """{"item":{"id":"42","subject":"Amber Station","board":{"slug":"science-fiction-7","name":"Sci-Fi"},"book":{"author":"A. Author","narrator":"Book Voice","format":"mp3"},"details":{"narrator":"Detail Voice","format":"m4b","duration":"11h 20m","sizeBytes":274726912,"description":"Signal mystery","coverUrl":"javascript:alert(1)"}}}""")
                    path == "/api/abook/v1/books/43" ->
                        MockResponse(body = """{"item":{"id":"43","subject":"Lan Cover","details":{"coverUrl":"https://192.168.1.50/secret.jpg"}}}""")
                    path == "/api/abook/v1/books/44" ->
                        MockResponse(body = """{"item":{"id":"44","subject":"Good Cover","details":{"coverUrl":"https://covers.example.com/a.jpg"}}}""")
                    path == "/api/abook/v1/books/45" ->
                        MockResponse(body = """{"item":{"id":"999","subject":"Wrong ID"}}""")
                    path == "/api/abook/v1/books/42/unlock" && request.method == "POST" ->
                        MockResponse(body = """{"discussionId":"42","postId":"99","searchString":"$sampleCode","password":"archive-secret","thanked":true}""")
                    else -> MockResponse(code = 404)
                }
            }
        }
        try {
            val client = AbookClient("$origin/book/", "abook_TESTKEY", paceMillis = 0)
            client.check()

            val results = client.search("a".repeat(200))
            assertEquals(120, gotSearchQ.length)
            assertEquals(1, results.size)
            assertEquals("$origin/d/108042", results[0].sourceUrl)
            assertEquals("M4B", results[0].format)
            assertEquals(AbookBoard.History, results[0].board)

            val page = client.latest(AbookBoard.SciFi)
            assertEquals(1, page.items.size)
            assertEquals("42", page.nextBefore)

            val det = client.details(page.items[0])
            assertEquals("Detail Voice", det.narrator)
            assertEquals("M4B", det.format)
            assertEquals("11h 20m", det.duration)
            assertEquals(274726912L, det.sizeBytes)
            assertEquals("", det.coverUrl)

            // LAN / private IP cover URLs are stripped (SSRF defense), public HTTPS allowed.
            assertEquals("", client.details(AbookEntry("43", "Lan Cover")).coverUrl)
            assertEquals("https://covers.example.com/a.jpg", client.details(AbookEntry("44", "Good Cover")).coverUrl)
            // Mismatched discussion ID in detail payload is rejected.
            assertTrue(runCatching { client.details(AbookEntry("45", "Mismatch")) }.exceptionOrNull() is Unreachable)

            val unlocked = client.unlock("42")
            assertEquals(sampleCode, unlocked.searchString)
            assertEquals("archive-secret", unlocked.password)
            assertTrue(unlocked.thanked)
        } finally {
            srv.close()
        }
    }

    @Test fun abookClientLatestAllDecodesRichBookMetadataAndPagination() = runBlocking {
        val srv = MockWebServer()
        srv.start()
        val origin = srv.url("/").toString().trimEnd('/')
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath != "/api/abook/v1/books") return MockResponse(code = 404)
                val before = request.url.queryParameter("before")
                return when (before) {
                    null -> MockResponse(
                        body = """{"items":[
                            {"id":"201","subject":"Frank Herbert - Dune (M4B)","board":{"slug":"science-fiction-7","name":"Sci-Fi"},"book":{"title":"Dune","author":"Frank Herbert","narrator":"Scott Brick","format":"m4b","duration":"21h 2m","year":1965,"series":"Dune","seriesNumber":1}},
                            {"id":"202","subject":"Fallback Thread Title","board":{"slug":"history-34","name":"History"},"book":{"author":"B. Historian","year":"2021","series":"Chronicles"}}
                        ],"nextBefore":"202"}""",
                    )
                    "202" -> MockResponse(
                        body = """{"items":[
                            {"id":"200","subject":"Older Book","board":{"slug":"general-fiction-13","name":"Fiction"},"book":{"title":"Older Book","author":"C. Writer","year":999}}
                        ],"nextBefore":null}""",
                    )
                    else -> MockResponse(code = 404)
                }
            }
        }
        try {
            val client = AbookClient(origin, "abook_TESTKEY", paceMillis = 0)
            val page1 = client.latestAll()
            assertEquals(2, page1.items.size)
            assertEquals("202", page1.nextBefore)

            val first = page1.items[0]
            assertEquals("Dune", first.cleanTitle)
            assertEquals("Dune", first.displayTitle)
            assertEquals("Frank Herbert", first.author)
            assertEquals("Scott Brick", first.narrator)
            assertEquals("M4B", first.format)
            assertEquals("21h 2m", first.duration)
            assertEquals(1965, first.year)
            assertEquals("Dune #1", first.series)
            assertEquals(AbookBoard.SciFi, first.board)

            val second = page1.items[1]
            assertEquals("", second.cleanTitle)
            assertEquals("Fallback Thread Title", second.displayTitle)
            assertEquals(2021, second.year)
            assertEquals("Chronicles", second.series)

            val page2 = client.latestAll("202")
            assertEquals(1, page2.items.size)
            assertNull(page2.nextBefore)
            assertEquals(0, page2.items[0].year) // out-of-range year ignored
        } finally {
            srv.close()
        }
    }

    @Test fun abookClientMapsUnlockRefusalsRedirectsAndRetryAfter() = runBlocking {
        val cases = listOf(
            Triple(302, "", "That abook.link address redirects elsewhere; use https://abook.link/ directly."),
            Triple(401, """{"error":{"code":"invalid_key"}}""", "abook.link key is invalid, expired or revoked."),
            Triple(403, """{"error":{"code":"insufficient_scope"}}""", "abook.link key cannot unlock; make a \"Look up and unlock\" key."),
            Triple(422, """{"error":{"code":"no_release"}}""", "This abook.link thread has no release to unlock."),
            Triple(429, """{"error":{"code":"unlock_limit"}}""", "abook.link daily unlock limit reached; try again in 5h12m."),
            Triple(500, """{"error":{"code":"boom"}}""", "abook.link may have recorded the thanks; confirming again is safe."),
        )
        for ((status, body, expected) in cases) {
            val srv = MockWebServer()
            srv.start()
            srv.enqueue(
                MockResponse.Builder()
                    .code(status)
                    .apply { if (status == 429) addHeader("Retry-After", "18720") }
                    .body(body)
                    .build(),
            )
            try {
                val client = AbookClient(srv.url("/").toString(), "abook_TEST", paceMillis = 0)
                val err = attempt { client.unlock("108042") }
                assertEquals(expected, err)
            } finally {
                srv.close()
            }
        }
    }

    @Test fun nzbKingSignsInQuotesDashedCodesHandlesNestedDivsAndPostLoginMiss() = runBlocking {
        val hitIdUpper = "60F60FC22DF7583B0E42E96F"
        val hitIdLower = hitIdUpper.lowercase()
        val dashedCode = "abook.link - $sampleCode"
        var signIns = 0
        val srv = MockWebServer()
        srv.start()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookies = request.headers["Cookie"].orEmpty()
                val signedIn = "sessionid=" in cookies
                val path = request.url.encodedPath
                return when {
                    path == "/signin.html" -> MockResponse.Builder()
                        .addHeader("Set-Cookie", "csrftoken=tok123; Path=/")
                        .body("""<form method="post" action="/signin/"><input name="user"><input type="hidden" name="csrfmiddlewaretoken" value="tok123"></form>""")
                        .build()
                    path == "/signin/" -> {
                        val body = request.body?.utf8().orEmpty()
                        if ("csrftoken=tok123" !in cookies || "csrfmiddlewaretoken=tok123" !in body || "user=kinguser" !in body) {
                            MockResponse(code = 403)
                        } else {
                            signIns++
                            MockResponse.Builder()
                                .addHeader("Set-Cookie", "sessionid=$signIns; Path=/")
                                .body("""{"status":0}""")
                                .build()
                        }
                    }
                    path == "/search/" -> {
                        val q = request.url.queryParameter("q").orEmpty()
                        if ("NOMATCHCODE" in q) {
                            // Even if signed-out page says "did not match any documents", must sign in first!
                            if (!signedIn) MockResponse(body = """<div>Your search did not match any documents.</div><a href="/signin.html">Sign in</a>""")
                            else MockResponse(body = """<div>Your search did not match any documents.</div>""")
                        } else if (!q.startsWith("\"") || !q.endsWith("\"")) {
                            MockResponse(body = """<div class='search-results'></div>""")
                        } else if (!signedIn) {
                            MockResponse(body = """<div class='search-results'><div class='search-result'><div class='search-subject'>$dashedCode</div></div></div><a href="/signin.html">Sign in</a>""")
                        } else {
                            MockResponse(body = """<div class='search-results'>
                                <div class='search-result'><div class='search-select'><input type="checkbox" name="nzb" value="000000000000000000000001"></div><div class='search-subject'><div>nested</div>[1/2] &quot;$dashedCode.par2&quot;<br>parts: 0/0</div></div>
                                <div class='search-result'><div class='search-select'><input type="checkbox" name="nzb" value="$hitIdUpper"></div><div class='search-subject'><div><span>deep</span></div>[1/2] &quot;$dashedCode.par2&quot; yEnc<br><a href="/nzb:$hitIdUpper/">NZB</a> parts: 12/12</div></div>
                                <div class='search-result'><div class='search-select'><input type="checkbox" name="nzb" value="000000000000000000000002"></div><div class='search-subject'>[1/2] &quot;$dashedCode.par2&quot;<br>parts: 8/9</div></div>
                            </div>""")
                        }
                    }
                    path == "/nzb:$hitIdLower/" && signedIn -> MockResponse(body = sampleNzb)
                    else -> MockResponse(code = 404)
                }
            }
        }
        try {
            val king = NzbKingClient(srv.url("/").toString(), "kinguser", "kingpass")
            val resolver = NzbResolver(nzbIndexOrigin = srv.url("/").toString(), binsearchOrigin = srv.url("/").toString(), king = king)
            val data1 = resolver.find(dashedCode)
            val data2 = resolver.find(dashedCode)
            assertEquals(1, signIns)
            val text1 = String(data1, StandardCharsets.UTF_8)
            assertTrue(text1.contains("""encoding="UTF-8""""))
            assertFalse("<!DOCTYPE" in text1)
            assertEquals(text1, String(data2, StandardCharsets.UTF_8))

            // Post-login "did not match any documents" throws IndexMiss.NoMatch cleanly.
            assertTrue(runCatching { king.find("NOMATCHCODE") }.exceptionOrNull() is IndexMiss.NoMatch)

            // Fresh signed-out client hitting "did not match any documents" + Sign-in signs in BEFORE deciding NoMatch!
            val freshKing = NzbKingClient(srv.url("/").toString(), "kinguser", "kingpass")
            assertTrue(runCatching { freshKing.find("NOMATCHCODE") }.exceptionOrNull() is IndexMiss.NoMatch)
            assertEquals(2, signIns)
        } finally {
            srv.close()
        }
    }

    @Test fun easyNewsClientChecksAuthSkipsNzbFilesAndFetchesNzb() = runBlocking {
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("ezuser:ezpass".toByteArray(StandardCharsets.UTF_8))
        var dlFormBody = ""
        val srv = MockWebServer()
        srv.start()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.headers["Authorization"] != expectedAuth) return MockResponse(code = 401)
                return when (request.url.encodedPath) {
                    "/2.0/search/solr-search/" -> MockResponse(
                        body = """{"data":[
                            {"0":"hashNzb","10":"$sampleCode [01/01] - \"$sampleCode.nzb\"","11":".nzb","19":"set1","sig":"sigNzb"},
                            {"0":"hashA","10":"$sampleCode [01/02] - \"part1.rar\"","11":".rar","19":"set1","sig":"sigA"},
                            {"0":"hashB","10":"$sampleCode [02/02] - \"part2.rar\"","11":".rar","19":"set1","sig":"sigB"}
                        ]}""",
                    )
                    "/2.0/api/dl-nzb" -> {
                        dlFormBody = request.body?.utf8().orEmpty()
                        MockResponse(body = sampleNzb)
                    }
                    else -> MockResponse(code = 404)
                }
            }
        }
        try {
            val bad = EasyNewsClient(srv.url("/").toString(), "ezuser", "wrong")
            assertTrue(runCatching { bad.check() }.exceptionOrNull() is Refused)

            val easy = EasyNewsClient(srv.url("/").toString(), "ezuser", "ezpass")
            easy.check()
            val nzb = easy.find(sampleCode)
            assertTrue(String(nzb, StandardCharsets.UTF_8).contains("<nzb"))
            // .nzb entry excluded; .rar entries included with sig and id.
            assertFalse("hashNzb" in dlFormBody)
            assertTrue("sig=sigA" in dlFormBody && "hashA|" in dlFormBody)
            assertTrue("sig=sigB" in dlFormBody && "hashB|" in dlFormBody)
        } finally {
            srv.close()
        }
    }

    @Test fun resolverFallsBackFromNzbIndexToBinsearchAndReportsSteps() = runBlocking {
        val binId = Base64.getEncoder().encodeToString("e13c740f-7aa7-35e0-84e0-f1bc365aade6".toByteArray(StandardCharsets.UTF_8))
        val srv = MockWebServer()
        srv.start()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/search" -> MockResponse(body = """{"data":{"content":[]},"error":false}""")
                "/search" -> MockResponse(body = """<table><tr><td><input type="checkbox" name="$binId"/></td><td><a href="/details/$binId">$sampleCode &#x26; &#x1F4D6; [01/10]</a><span class="badge complete">10 complete Files</span></td></tr></table>""")
                "/nzb" -> MockResponse(body = sampleNzb)
                else -> MockResponse(code = 404)
            }
        }
        try {
            val steps = mutableListOf<GrabStep>()
            val resolver = NzbResolver(nzbIndexOrigin = srv.url("/").toString(), binsearchOrigin = srv.url("/").toString())
            val data = resolver.find(sampleCode) { steps += it }
            assertTrue(String(data, StandardCharsets.UTF_8).contains("<nzb"))
            assertEquals(listOf("nzbindex", "nzbindex", "binsearch", "binsearch"), steps.map { it.key })
            assertEquals(GrabState.Missed, steps[1].state)
            assertEquals(GrabState.Done, steps[3].state)
            assertFalse(steps.any { sampleCode in it.text })
        } finally {
            srv.close()
        }
    }

    @Test fun nzbValidationRejectsLongPrologXxeUtf16AndEmitsCanonicalDtdFreeUtf8() {
        val ok = validateAndNormalizeNzb(sampleNzb.toByteArray(StandardCharsets.ISO_8859_1))
        val okText = String(ok, StandardCharsets.UTF_8)
        assertTrue(okText.startsWith("""<?xml version="1.0" encoding="UTF-8"?>"""))
        assertFalse("<!DOCTYPE" in okText)
        assertEquals(listOf("""[1/2] "VC9M5X0VaASPeK2I8.par2" (1/1)"""), nzbSubjects(ok))

        // Windows-1252 / Latin-1 alias works cleanly.
        val win1252 = sampleNzb.replace("iso-8859-1", "windows-1252")
        val okWin = validateAndNormalizeNzb(win1252.toByteArray(StandardCharsets.ISO_8859_1))
        assertTrue(String(okWin, StandardCharsets.UTF_8).contains("""encoding="UTF-8""""))

        // XXE beyond 4 KiB comment prolog MUST be rejected (fixes A-C1 bypass).
        val padding = "<!-- " + "A".repeat(5000) + " -->"
        val deepXxe = """<?xml version="1.0"?>$padding<!DOCTYPE nzb [<!ENTITY x SYSTEM "file:///etc/passwd">]><nzb><file subject="a"><segments><segment bytes="1" number="1">&x;</segment></segments></file></nzb>"""
        assertTrue(runCatching { validateAndNormalizeNzb(deepXxe.toByteArray(StandardCharsets.UTF_8)) }.isFailure)

        // Billion-laughs internal entity MUST be rejected.
        val lol = """<?xml version="1.0"?><!DOCTYPE nzb [<!ENTITY a "lol"><!ENTITY b "&a;&a;">]><nzb><file subject="a"><segments><segment bytes="1" number="1">&b;</segment></segments></file></nzb>"""
        assertTrue(runCatching { validateAndNormalizeNzb(lol.toByteArray(StandardCharsets.UTF_8)) }.isFailure)

        // UTF-16 encoded NZB payload MUST be rejected.
        val utf16 = sampleNzb.toByteArray(StandardCharsets.UTF_16BE)
        assertTrue(runCatching { validateAndNormalizeNzb(utf16) }.isFailure)

        assertTrue(runCatching { validateAndNormalizeNzb("<html>login required</html>".toByteArray()) }.isFailure)
        assertEquals("Amber Station", abookJobName("  Amber/Station\\  .. ", "fallback"))
        assertEquals("fallback", abookJobName("///...", "fallback"))

        // Multi-byte UTF-8 job title capped at <= 180 bytes.
        val cjk = "漢".repeat(100)
        val capped = abookJobName(cjk, "fallback")
        assertTrue(capped.toByteArray(StandardCharsets.UTF_8).size <= 180)
    }

    @Test fun audiobookArtResolvesAudibleItunesOpenLibraryAndPersistsCache() = runBlocking {
        val srv = MockWebServer()
        srv.start()
        val origin = srv.url("/").toString().trimEnd('/')
        var requests = 0
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests++
                val path = request.url.encodedPath
                return when (path) {
                    "/1.0/catalog/products" -> {
                        val title = request.url.queryParameter("title").orEmpty()
                        val kw = request.url.queryParameter("keywords").orEmpty()
                        when {
                            title == "Project Hail Mary" -> MockResponse(
                                body = """{"products":[
                                    {"asin":"B08G9PRS1K","title":"Project Hail Mary","authors":[{"name":"Andy Weir"}],"narrators":[{"name":"Ray Porter"}],"product_images":{"500":"https://m.media-amazon.com/images/I/hailmary500.jpg"},"runtime_length_min":970,"rating":{"overall_distribution":{"average_rating":4.89,"display_average_rating":"4.9","num_ratings":142000}}}
                                ]}""",
                            )
                            title == "Keyword Hit" -> MockResponse(body = """{"products":[]}""")
                            "Keyword Hit" in kw -> MockResponse(
                                body = """{"products":[
                                    {"asin":"B00KEYWORD","title":"Keyword Hit: Special Edition","authors":[{"name":"Jane Author"}],"product_images":{"500":"https://m.media-amazon.com/images/I/kw500.jpg"},"runtime_length_min":420,"rating":{"overall_distribution":{"average_rating":4.61,"display_average_rating":"4.6","num_ratings":80}}}
                                ]}""",
                            )
                            else -> MockResponse(body = """{"products":[]}""")
                        }
                    }
                    "/search" -> {
                        val term = request.url.queryParameter("term").orEmpty()
                        if ("Apple Only" in term) {
                            MockResponse(
                                body = """{"results":[
                                    {"collectionName":"Apple Only (Unabridged)","artistName":"Sam Writer","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/Books/100x100bb.jpg"}
                                ]}""",
                            )
                        } else {
                            MockResponse(body = """{"results":[]}""")
                        }
                    }
                    "/search.json" -> {
                        val title = request.url.queryParameter("title").orEmpty()
                        if (title == "Open Library Book") {
                            MockResponse(
                                body = """{"docs":[
                                    {"title":"Open Library Book","author_name":["Ada Story"],"cover_i":987654}
                                ]}""",
                            )
                        } else {
                            MockResponse(body = """{"docs":[]}""")
                        }
                    }
                    else -> MockResponse(code = 404)
                }
            }
        }
        val tmpDir = Files.createTempDirectory("duck-art-test").toFile()
        val cacheFile = File(tmpDir, "abook_art_v1.json")
        try {
            val client = AudiobookArtClient(
                audibleOrigin = origin,
                itunesOrigin = origin,
                openLibraryOrigin = origin,
                appleRssOrigin = origin,
                cacheFile = cacheFile,
            )

            // 1. Direct Audible title+author hit
            val hailEntry = AbookEntry("1", "Andy Weir - Project Hail Mary", cleanTitle = "Project Hail Mary", author = "Andy Weir")
            val hail = client.resolve(hailEntry)
            assertNotNull(hail)
            assertEquals("https://m.media-amazon.com/images/I/hailmary500.jpg", hail!!.coverUrl)
            assertEquals(4.9, hail.rating, 0.001)
            assertEquals(142000, hail.ratingCount)
            assertEquals("16h 10m", hail.duration)
            assertEquals("Ray Porter", hail.narrator)
            assertEquals("Audible", hail.source)

            // 2. Audible title+author miss -> Audible keywords hit
            val kwEntry = AbookEntry("2", "Keyword Hit", cleanTitle = "Keyword Hit", author = "Jane Author")
            val kw = client.resolve(kwEntry)
            assertEquals("https://m.media-amazon.com/images/I/kw500.jpg", kw?.coverUrl)
            assertEquals("7h", kw?.duration)

            // 3. Audible miss -> iTunes hit with 100x100bb -> 600x600bb upgrade
            val appleEntry = AbookEntry("3", "Apple Only (Unabridged)", cleanTitle = "Apple Only", author = "Sam Writer")
            val apple = client.resolve(appleEntry)
            assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Books/600x600bb.jpg", apple?.coverUrl)
            assertEquals("Apple Books", apple?.source)

            // 4. Audible + iTunes miss -> Open Library hit
            val olEntry = AbookEntry("4", "Open Library Book", cleanTitle = "Open Library Book", author = "Ada Story")
            val ol = client.resolve(olEntry)
            assertEquals("https://covers.openlibrary.org/b/id/987654-L.jpg", ol?.coverUrl)
            assertEquals("Open Library", ol?.source)

            // 5. Direct cover remember rejects private LAN / javascript URLs and persists valid HTTPS
            val directEntry = AbookEntry("5", "Direct Book", cleanTitle = "Direct Book", author = "Direct Author")
            client.rememberDirectCover(directEntry, "javascript:alert(1)")
            client.rememberDirectCover(directEntry, "https://192.168.1.2/cover.jpg")
            client.rememberDirectCover(directEntry, "https://covers.example.com/direct.jpg")

            // 6. Fresh client reads persisted disk cache with zero network requests
            val countBeforeReload = requests
            val reloaded = AudiobookArtClient(
                audibleOrigin = origin,
                itunesOrigin = origin,
                openLibraryOrigin = origin,
                appleRssOrigin = origin,
                cacheFile = cacheFile,
            )
            assertEquals("https://m.media-amazon.com/images/I/hailmary500.jpg", reloaded.resolve(hailEntry)?.coverUrl)
            assertEquals("https://covers.example.com/direct.jpg", reloaded.resolve(directEntry)?.coverUrl)
            assertEquals(countBeforeReload, requests)
        } finally {
            srv.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test fun audiobookArtTrendingChartsAndTopRatedFiltering() = runBlocking {
        val srv = MockWebServer()
        srv.start()
        val origin = srv.url("/").toString().trimEnd('/')
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/v2/au/audio-books/top/25/audio-books.json" -> MockResponse(code = 404)
                "/api/v2/us/audio-books/top/25/audio-books.json" -> MockResponse(
                    body = """{"feed":{"results":[
                        {"id":"1001","name":"Red Rising (Unabridged)","artistName":"Pierce Brown","releaseDate":"2014-01-28","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg","genres":[{"name":"Audiobooks"},{"name":"Sci-Fi & Fantasy"}]},
                        {"id":"1002","name":"No Art Book","artistName":"Nobody","artworkUrl100":"http://insecure.example/100x100bb.jpg"}
                    ]}}""",
                )
                "/1.0/catalog/products" -> MockResponse(
                    body = """{"products":[
                        {"asin":"B01","title":"English Classic (Unabridged)","language":"english","authors":[{"name":"Author One"}],"narrators":[{"name":"Voice One"}],"product_images":{"500":"https://m.media-amazon.com/images/I/c1.jpg"},"runtime_length_min":545,"release_date":"2020-05-01","rating":{"overall_distribution":{"average_rating":4.89,"display_average_rating":"4.9","num_ratings":200}}},
                        {"asin":"B02","title":"English Classic","language":"english","authors":[{"name":"Author One"}],"product_images":{"500":"https://m.media-amazon.com/images/I/c1dup.jpg"},"rating":{"overall_distribution":{"average_rating":4.81,"display_average_rating":"4.8","num_ratings":100}}},
                        {"asin":"B03","title":"Too Few Reviews","language":"english","authors":[{"name":"Author Two"}],"product_images":{"500":"https://m.media-amazon.com/images/I/c3.jpg"},"rating":{"overall_distribution":{"average_rating":5.0,"display_average_rating":"5.0","num_ratings":5}}},
                        {"asin":"B04","title":"Deutsch Buch","language":"german","authors":[{"name":"Autor Drei"}],"product_images":{"500":"https://m.media-amazon.com/images/I/c4.jpg"},"rating":{"overall_distribution":{"average_rating":4.89,"display_average_rating":"4.9","num_ratings":500}}}
                    ]}""",
                )
                else -> MockResponse(code = 404)
            }
        }
        try {
            val client = AudiobookArtClient(audibleOrigin = origin, appleRssOrigin = origin)

            // Falls back from 404 AU feed to US feed, strips suffix, upgrades 600x600bb, filters insecure cover.
            val trending = client.trending("AU")
            assertEquals(1, trending.size)
            assertEquals("Red Rising", trending[0].title)
            assertEquals("Pierce Brown", trending[0].author)
            assertEquals("https://is1-ssl.mzstatic.com/image/thumb/x/600x600bb.jpg", trending[0].coverUrl)
            assertEquals("Sci-Fi & Fantasy", trending[0].genre)
            assertEquals(2014, trending[0].year)

            // Filters out non-English, num_ratings < 25, and deduplicates same (title, author).
            val rated = client.topRated(10)
            assertEquals(1, rated.size)
            assertEquals("English Classic", rated[0].title)
            assertEquals("Voice One", rated[0].narrator)
            assertEquals("9h 5m", rated[0].duration)
            assertEquals(2020, rated[0].year)
        } finally {
            srv.close()
        }
    }

    @Test fun audiobookArtMatchingAndFormattingHelpers() {
        assertTrue(matchScore("Dune", "Frank Herbert", "Dune (Unabridged)", "Frank Herbert") >= 100)
        assertTrue(matchScore("The Martian", "Andy Weir", "The Martian", "Andy Weir") >= 100)
        assertEquals(0, matchScore("Dune", "Frank Herbert", "Dune", "Wrong Author"))
        assertEquals(0, matchScore("Dune", "Frank Herbert", "Completely Unrelated", "Frank Herbert"))
        assertTrue(matchScore("The Way of Kings", "Brandon Sanderson", "The Way of Kings", "B. Sanderson") > 0)
        assertTrue(matchScore("Project Hail Mary", "Andy Weir", "Project Hail Mary", "A. W.") > 0)

        assertEquals("https://is1-ssl.mzstatic.com/x/600x600bb.jpg", upgradeAppleArt("https://is1-ssl.mzstatic.com/x/100x100bb.jpg"))
        assertEquals("", upgradeAppleArt("http://insecure.example/100x100bb.jpg"))
        assertEquals("Foundation", stripAudiobookSuffix("Foundation (Unabridged) [M4B]"))
        assertEquals("11h 20m", formatRuntimeMinutes(680))
        assertEquals("3h", formatRuntimeMinutes(180))
        assertEquals("45m", formatRuntimeMinutes(45))
        assertEquals("", formatRuntimeMinutes(0))
        assertEquals("dune|frank herbert", artCacheKey(AbookEntry("9", "Frank Herbert - Dune", cleanTitle = "Dune", author = "Frank Herbert")))
    }

    @Test fun backupAndDeepLinkSupportAudiobooks() {
        val cfg = AbookConfig("https://abook.link/", "abook_test123", "audio", "u1", "p1", "u2", "p2")
        val restored = openBackup(Backup(abook = cfg).lock("long-pass-1"), "long-pass-1")
        assertEquals(cfg, restored.abook)
        assertNull(openBackup(Backup().lock("long-pass-1"), "long-pass-1").abook)

        assertEquals(DeepLink.OpenTab(Tab.Home, homeAudiobooks = true), parseDeepLink("duck://audiobooks"))
        assertEquals(DeepLink.OpenTab(Tab.Home, homeAudiobooks = true), parseDeepLink("duck://books"))
    }

    @Test fun anUnreachableCoverSourceIsNotRememberedAsNoCover() = runBlocking {
        var up = false
        var asked = 0
        val srv = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    asked++
                    return if (up) MockResponse(body = """{"products":[],"results":[],"docs":[]}""") else MockResponse(code = 503)
                }
            }
            start()
        }
        val origin = srv.url("/").toString().trimEnd('/')
        val client = AudiobookArtClient(audibleOrigin = origin, itunesOrigin = origin, openLibraryOrigin = origin)
        val entry = AbookEntry("1", "A Book", cleanTitle = "A Book", author = "A Writer")
        assertTrue(runCatching { client.resolve(entry) }.exceptionOrNull() is java.io.IOException)
        up = true
        val before = asked
        assertNull(client.resolve(entry))
        assertTrue("asked again once it answers", asked > before)
        val after = asked
        // A real "no such book" is remembered.
        assertNull(client.resolve(entry))
        assertEquals(after, asked)
        srv.close()
    }
}
