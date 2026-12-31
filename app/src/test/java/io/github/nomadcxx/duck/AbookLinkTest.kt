package io.github.nomadcxx.duck

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class AbookLinkTest {
    private val sampleCode = "VC9M5X0VaASPeK2I8"
    private val sampleNzb =
        """<?xml version="1.0" encoding="iso-8859-1" ?><!DOCTYPE nzb PUBLIC "-//newzBin//DTD NZB 1.0//EN" "http://www.newzbin.com/DTD/nzb/nzb-1.0.dtd"><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"><file poster="p" date="1" subject="[1/2] &quot;VC9M5X0VaASPeK2I8.par2&quot; (1/1)"><groups><group>alt.binaries.mp3.abooks</group></groups><segments><segment bytes="42" number="1">a@b</segment></segments></file></nzb>"""

    @Test fun abookClientRejectsBadKeysWithoutLeakingSecret() {
        try {
            AbookClient("https://abook.link/", "wrong-secret", paceMillis = 0)
            fail("Expected Refused")
        } catch (e: Refused) {
            assertFalse(e.message.orEmpty().contains("wrong-secret"))
        }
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

            val unlocked = client.unlock("42")
            assertEquals(sampleCode, unlocked.searchString)
            assertEquals("archive-secret", unlocked.password)
            assertTrue(unlocked.thanked)
        } finally {
            srv.close()
        }
    }

    @Test fun abookClientMapsUnlockRefusalsAndRetryAfter() = runBlocking {
        val cases = listOf(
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

    @Test fun nzbKingSignsInQuotesDashedCodesAndReusesSession() = runBlocking {
        val hitId = "60f60fc22df7583b0e42e96f"
        val dashedCode = "abook.link - $sampleCode"
        var signIns = 0
        val srv = MockWebServer()
        srv.start()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookies = request.headers["Cookie"].orEmpty()
                val signedIn = "sessionid=1" in cookies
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
                        if (!q.startsWith("\"") || !q.endsWith("\"")) {
                            MockResponse(body = """<div class='search-results'></div>""")
                        } else if (!signedIn) {
                            MockResponse(body = """<div class='search-results'><div class='search-result'><div class='search-subject'>$dashedCode</div></div></div><a href="/signin.html">Sign in</a>""")
                        } else {
                            MockResponse(body = """<div class='search-results'>
                                <div class='search-result'><div class='search-select'><input type="checkbox" name="nzb" value="$hitId"></div><div class='search-subject'>[1/2] &quot;$dashedCode.par2&quot; yEnc<br><a href="/nzb:$hitId/">NZB</a> parts: 12/12</div></div>
                                <div class='search-result'><div class='search-select'><input type="checkbox" name="nzb" value="000000000000000000000002"></div><div class='search-subject'>[1/2] &quot;$dashedCode.par2&quot;<br>parts: 8/9</div></div>
                            </div>""")
                        }
                    }
                    path == "/nzb:$hitId/" && signedIn -> MockResponse(body = sampleNzb)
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
            assertTrue(String(data1, StandardCharsets.UTF_8).contains("""encoding="UTF-8""""))
            assertEquals(String(data1, StandardCharsets.UTF_8), String(data2, StandardCharsets.UTF_8))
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
                "/search" -> MockResponse(body = """<table><tr><td><input type="checkbox" name="$binId"/></td><td><a href="/details/$binId">$sampleCode [01/10]</a><span class="badge complete">10 complete Files</span></td></tr></table>""")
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

    @Test fun nzbValidationRejectsXxeAndHtmlAndNormalizesLatin1() {
        val ok = validateAndNormalizeNzb(sampleNzb.toByteArray(StandardCharsets.ISO_8859_1))
        assertTrue(String(ok, StandardCharsets.UTF_8).contains("""encoding="UTF-8""""))
        assertEquals(listOf("""[1/2] "VC9M5X0VaASPeK2I8.par2" (1/1)"""), nzbSubjects(ok))

        val xxe = """<?xml version="1.0"?><!DOCTYPE nzb [<!ENTITY x SYSTEM "file:///etc/passwd">]><nzb><file subject="a"><segments><segment bytes="1" number="1">&x;</segment></segments></file></nzb>"""
        assertTrue(runCatching { validateAndNormalizeNzb(xxe.toByteArray()) }.isFailure)
        assertTrue(runCatching { validateAndNormalizeNzb("<html>login required</html>".toByteArray()) }.isFailure)
        assertEquals("Amber Station", abookJobName("  Amber/Station\\  .. ", "fallback"))
        assertEquals("fallback", abookJobName("///...", "fallback"))
    }

    @Test fun backupAndDeepLinkSupportAudiobooks() {
        val cfg = AbookConfig("https://abook.link/", "abook_test123", "audio", "u1", "p1", "u2", "p2")
        val restored = openBackup(Backup(abook = cfg).lock("long-pass-1"), "long-pass-1")
        assertEquals(cfg, restored.abook)
        assertNull(openBackup(Backup().lock("long-pass-1"), "long-pass-1").abook)

        assertEquals(DeepLink.OpenTab(Tab.Home, homeAudiobooks = true), parseDeepLink("duck://audiobooks"))
        assertEquals(DeepLink.OpenTab(Tab.Home, homeAudiobooks = true), parseDeepLink("duck://books"))
    }
}
