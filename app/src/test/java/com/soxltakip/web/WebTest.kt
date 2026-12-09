package com.soxltakip.web

import com.soxltakip.core.GapRow
import com.soxltakip.core.Synth
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class WebTest {

    private fun repo(seconds: Int = 1800): Pair<MemRepo, Long> {
        val start = 1_800_000_000L
        val r = MemRepo()
        val s = Synth(start)
        repeat(seconds) { r.add(s.step()) }
        r.gapsList.add(GapRow(start + 100, start + 105, "kitap", "test"))
        return r to start
    }

    @Test
    fun passwordHashing() {
        val h = PasswordHasher.hash("gizli-şifre")
        assertTrue(PasswordHasher.verify("gizli-şifre", h))
        assertFalse(PasswordHasher.verify("yanlis", h))
        assertFalse(PasswordHasher.verify("x", "bozuk"))
    }

    @Test
    fun loginSessionsAndLockout() {
        var now = 1_000_000L
        val store = MemAuthStore()
        val auth = AuthManager(store) { now }
        val ok = auth.login("deneme123")
        assertTrue(ok is AuthManager.LoginResult.Ok)
        val token = (ok as AuthManager.LoginResult.Ok).token
        assertTrue(auth.check(token))
        assertTrue(store.sessions.containsKey(token))
        assertFalse(auth.check("yok"))
        repeat(4) { assertTrue(auth.login("x") is AuthManager.LoginResult.Wrong) }
        assertTrue(auth.login("x") is AuthManager.LoginResult.Wrong)
        assertTrue(auth.login("deneme123") is AuthManager.LoginResult.Locked)
        now += 31_000
        assertTrue(auth.login("deneme123") is AuthManager.LoginResult.Ok)
        now += AuthManager.TTL_MS + 1
        assertFalse(auth.check(token))
        assertTrue(AuthManager(MemAuthStore(null)).login("a") is AuthManager.LoginResult.NoPassword)
    }

    @Test
    fun apiJsonIsValid() {
        val (r, start) = repo()
        val api = ApiJson(r, FakeStatus())
        val to = start + 1799
        val ser = Json.parseToJsonElement(api.series(start, to)).jsonObject
        assertEquals(1, ser["res"]!!.jsonPrimitive.int)
        assertEquals(1800, ser["t"]!!.jsonArray.size)
        assertEquals(1800, ser["i05"]!!.jsonArray.size)
        val hm = Json.parseToJsonElement(api.heatmap(start, to)).jsonObject
        assertTrue(hm["cells"]!!.jsonArray.size > 1000)
        assertEquals(240, hm["cols"]!!.jsonPrimitive.int)
        val an = Json.parseToJsonElement(api.analysis(start, to)).jsonObject
        assertTrue(an["summary"]!!.jsonArray.isNotEmpty())
        Json.parseToJsonElement(api.walls(start * 1000, to * 1000))
        Json.parseToJsonElement(api.largeTrades(start * 1000, to * 1000))
        Json.parseToJsonElement(api.gaps(start, to))
        Json.parseToJsonElement(api.logs())
        assertTrue(Json.parseToJsonElement(api.analysis(start, start + 4 * 86400)).jsonObject.containsKey("error"))
        // uzun aralık → toplulaştırılmış çözünürlük
        assertEquals(60, ApiJson.resolutionFor(86400))
        val agg = Json.parseToJsonElement(api.series(start, start + 13 * 3600)).jsonObject
        assertEquals(60, agg["res"]!!.jsonPrimitive.int)
        assertEquals(30, agg["t"]!!.jsonArray.size)
    }

    @Test
    fun csvExports() {
        val (r, start) = repo(300)
        val api = ApiJson(r, FakeStatus())
        val sb = StringBuilder()
        api.csv("summary", start, start + 299, sb)
        val lines = sb.lines().filter { it.isNotBlank() }
        assertEquals(301, lines.size)
        assertEquals(lines[0].split(',').size, lines[1].split(',').size)
        val tr = StringBuilder(); api.csv("trades", start, start + 299, tr)
        assertTrue(tr.lines().size > 10)
    }

    @Test
    fun serverAuthAndEndpoints() {
        val (r, start) = repo(600)
        val port = ServerSocket(0).use { it.localPort }
        val assets = AssetSource { name -> if (name == "index.html") "<html>ok</html>".toByteArray() else null }
        val server = WebServer(port, r, FakeStatus(), AuthManager(MemAuthStore()), assets)
        server.start()
        try {
            fun get(path: String, cookie: String? = null): Pair<Int, String> {
                val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                if (cookie != null) c.setRequestProperty("Cookie", cookie)
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                return code to body
            }
            assertEquals(200, get("/").first)
            assertEquals(404, get("/../etc").first.let { if (it == 400) 404 else it })
            assertEquals(401, get("/api/status").first)
            assertEquals(401, get("/api/series").first)
            val c = URL("http://127.0.0.1:$port/api/login").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("password=deneme123".toByteArray()) }
            assertEquals(200, c.responseCode)
            val cookie = c.getHeaderField("Set-Cookie").substringBefore(';')
            assertTrue(cookie.startsWith("sid="))
            val (code, body) = get("/api/series?from=$start&to=${start + 599}", cookie)
            assertEquals(200, code)
            assertEquals(600, Json.parseToJsonElement(body).jsonObject["t"]!!.jsonArray.size)
            assertEquals(200, get("/api/analysis?from=$start&to=${start + 599}", cookie).first)
            val csv = get("/api/csv?type=walls&from=$start&to=${start + 599}", cookie)
            assertEquals(200, csv.first)
            assertTrue(csv.second.startsWith("zaman,"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun hocaPageAndFuturesProxy() {
        val (r, _) = repo(60)
        val port = ServerSocket(0).use { it.localPort }
        val asked = mutableListOf<String>()
        val server = WebServer(
            port, r, FakeStatus(), AuthManager(MemAuthStore()), AssetSource { null },
            hocaAssets = AssetSource { n -> if (n == "index.html") "<html>hoca</html>".toByteArray() else if (n == "engine.js") "x".toByteArray() else null },
            fapi = { pq -> asked += pq; if (pq.startsWith("/fapi/v1/klines")) 200 to "[[1,\"2\"]]" else 451 to "{\"msg\":\"bölge\"}" }
        )
        server.start()
        try {
            fun get(path: String): Pair<Int, String> {
                val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                return code to body
            }
            assertEquals("<html>hoca</html>", get("/hoca/").second)
            assertEquals("<html>hoca</html>", get("/hoca").second)
            assertEquals(200, get("/hoca/engine.js").first)
            assertEquals(404, get("/hoca/yok.js").first)
            val k = get("/hoca/fapi/fapi/v1/klines?symbol=SOXLUSDT&interval=1m&limit=1500")
            assertEquals(200, k.first)
            assertEquals("[[1,\"2\"]]", k.second)
            assertEquals("/fapi/v1/klines?symbol=SOXLUSDT&interval=1m&limit=1500", asked.last())
            assertEquals(451, get("/hoca/fapi/futures/data/globalLongShortAccountRatio?symbol=SOXLUSDT&period=5m&limit=1").first)
            val n = asked.size
            assertEquals(400, get("/hoca/fapi/fapi/v1/order?symbol=X%22").first)
            assertEquals(400, get("/hoca/fapi/api/v3/account").first)
            assertEquals(n, asked.size)
        } finally {
            server.stop()
        }
    }
}
