package me.yummydroid.app.data

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject

class AllohaBootstrapProtocolTest {
    private val pageUrl = "https://player.test/view"
    private val bootstrap = """
        <meta name="viewporti" content="seed"><script src="/build/app.test.js"></script>
        <script>
          const userParam = { "token": 'a\'b\\c\x21\u003F', ignored: [1, {nested: "x,y"}], domain: 'site.test' };
          const movie = { type: "episode", number: 2, autoplay: false };
          const fileList = JSON.parse( '{"active":{"id":"7"}}' );
        </script>
    """

    @Test fun decodesQuotedScalarsAndKeepsReadingAfterNestedValues() {
        val page = parseAllohaBootstrapPage(bootstrap, pageUrl)
        assertEquals("a'b\\c!?", page.userParam["token"]?.jsonPrimitive?.content)
        assertEquals(setOf("token", "domain"), page.userParam.keys)
        assertEquals("false", page.movie["autoplay"]?.jsonPrimitive?.content)
        assertEquals("7", page.fileList["active"]?.jsonObject?.get("id")?.jsonPrimitive?.content)
    }

    @Test fun skipsNestedObjectOptionsEvenAtTheEndOfAnAssignment() {
        val html = bootstrap.replace(
            "autoplay: false",
            """options: {type: "ignored", list: [1, 2]}, autoplay: false, extra: {value: "}"}""",
        )
        val movie = parseAllohaBootstrapPage(html, pageUrl).movie
        assertEquals(setOf("type", "number", "autoplay"), movie.keys)
        assertEquals("episode", movie["type"]?.jsonPrimitive?.content)
    }

    @Test fun rejectsIncompleteScalarsAndNonLiteralFileLists() {
        for ((original, invalid) in listOf(
            """\x21""" to """\xZZ""",
            """\x21""" to """\q""",
            """\u003F""" to """\u03""",
            "site.test" to " ",
            "type:" to "type",
            "autoplay: false }" to "autoplay: false",
            "\"id\":\"7\"" to "\"id\":\" \"",
            "}}' )" to "}}', transform )",
            "}}' )" to "}} )",
            "JSON.parse" to "readFiles",
        )) {
            assertTrue(original in bootstrap)
            assertFailsWith<UnsupportedAllohaBootstrap>(invalid) {
                parseAllohaBootstrapPage(bootstrap.replace(original, invalid), pageUrl)
            }
        }
    }

    @Test fun lineCommentsInsidePlayerOptionsDoNotHideLaterFieldsOrBreakQuotedUrls() {
        val html = """
            <meta name="viewporti" content="example"><script src="/build/app.a.js"></script>
            <script>
              const userParam = {
                token: "fixture", domain: "https://example.org",
                // Player load identifier for this session. Ignore } and ' inside this line.
                loadId: "123", autoplay: 0,
              };
              const movie = {type: "movie"};
              const fileList = JSON.parse('{"active":{"id":"1"}}');
            </script>
        """
        val page = parseAllohaBootstrapPage(html, "https://example.org/")
        assertEquals("https://example.org", page.userParam["domain"]?.jsonPrimitive?.content)
        assertEquals("123", page.userParam["loadId"]?.jsonPrimitive?.content)
    }

    @Test fun choosesDeclaredDefaultTranslationAheadOfArrayOrder() {
        val body = VIDEO_RESOLVER_JSON.parseToJsonElement("""{"hlsSource":[
            {"audioId":"first","quality":{"1080":"https://media.example/first.m3u8"}},
            {"audioId":"selected","default":true,"quality":{"720":"https://media.example/selected.m3u8"}}
        ]}""").jsonObject.withAllohaBootstrapSelection()
        val streams = body.toString().extractAllohaRuntimeStreams("https://player.example/")
        assertTrue(streams.isNotEmpty())
        assertTrue(streams.all { it.providerAudioId == "selected" })
    }
    @Test fun activeTranslationTakesPrecedenceOverTheDefaultAndIsNeverSubstituted() {
        for (id in listOf(9, 12)) {
            val payload = VIDEO_RESOLVER_JSON.parseToJsonElement("""{"currentSource":{"audioId":$id},"hlsSource":[
                {"audioId":5,"default":true,"quality":{"1080":"https://media.example/default.m3u8"}},
                {"audioId":9,"quality":{"720":"https://media.example/selected.m3u8"}}
            ]}""").jsonObject.withAllohaBootstrapSelection()
            val found = payload.toString().extractAllohaRuntimeStreams("https://player.example/")
            assertEquals(if (id == 9) listOf("9") else emptyList(), found.map { it.providerAudioId })
        }
    }

    @Test fun keepsFirstTranslationWhenTheProviderDoesNotDeclareADefault() {
        val body = VIDEO_RESOLVER_JSON.parseToJsonElement("""{"hlsSource":[
            {"audioId":"first","quality":{"720":"https://media.example/first.m3u8"}},
            {"audioId":"other","quality":{"1080":"https://media.example/other.m3u8"}}
        ]}""").jsonObject.withAllohaBootstrapSelection()
        val streams = body.toString().extractAllohaRuntimeStreams("https://player.example/")
        assertTrue(streams.isNotEmpty())
        assertTrue(streams.all { it.providerAudioId == "first" })
    }

    @Test fun parsesStrictBootstrap() {
        val html = """<meta name='viewporti' content='width=device-width&amp;seed=x'><script src='/build/app.abc-12.js'></script><script>const userParam={token:'token',domain:"example.org",device:0,hidden:JSON.parse('{"x":1}'),autoplay:0,start:'',audio:'a',subtitle:'s'}; const movie={id:'1',type:'movie'}; const fileList=JSON.parse('{"active":{"id":"42"}}');</script>"""
        val page = parseAllohaBootstrapPage(html, "https://example.org/embed/1")
        assertEquals("token", page.userParam["token"]!!.jsonPrimitive.content)
        assertEquals("width=device-width&seed=x", page.viewportSeed)
        assertEquals("https://example.org/build/app.abc-12.js", page.bundleUrl)
    }

    @Test fun rejectsMalformedAndCrossOriginBootstrap() {
        val base = """<meta name=viewporti content=x><script>const userParam={token:'x',domain:'d'};const movie={type:'m'};const fileList=JSON.parse('{"active":{"id":"1"}}');</script>"""
        assertEquals("https://example.org/build/app.a.js", parseAllohaBootstrapPage(
            base + "<script src='/build/app.a.js'>", "https://example.org/x").bundleUrl)
        assertFailsWith<UnsupportedAllohaBootstrap> { parseAllohaBootstrapPage(base, "https://example.org/x") }
        assertFailsWith<UnsupportedAllohaBootstrap> { parseAllohaBootstrapPage(base + "<script src='https://other.org/build/app.a.js'>", "https://example.org/x") }
    }

    @Test fun extractsOnlyHashPinnedGuardAndDecodesEscapes() {
        val bundle = "function Xk(){return zK['a'](1 + 2, 'g\\x75\\u0061rd');}"
        val normalized = bundle.replace("'g\\x75\\u0061rd'", "\"__PROVIDER_GUARD__\"")
        val hash = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("guard", extractAllohaBootstrapGuard(bundle, hash))
        assertEquals("rotated", extractAllohaBootstrapGuard(bundle.replace("'g\\x75\\u0061rd'", "'rotated'"), hash))
        assertFailsWith<UnsupportedAllohaBootstrap> { extractAllohaBootstrapGuard(bundle.replace("1 + 2", "1 + 3"), hash) }
    }
}
