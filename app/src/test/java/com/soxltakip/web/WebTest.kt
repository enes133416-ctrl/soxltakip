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
    fun multiSymbolEndpoints() {
        val start = 1_800_000_000L
        val main = MemRepo(); val ref = MemRepo()
        val a = com.soxltakip.core.Synth(start, beta = 1.5, lag = 3, seed = 5, btcSeed = 77)
        val b = com.soxltakip.core.Synth(start, beta = 1.0, lag = 1, seed = 9, btcSeed = 77, v0 = 130.0)
        repeat(1800) { main.add(a.step()); ref.add(b.step()) }
        val status = FakeStatus(syms = listOf("SOXLBUSDT", "NVDABUSDT"))
        val port = ServerSocket(0).use { it.localPort }
        val server = WebServer(port, mapOf("SOXLBUSDT" to main, "NVDABUSDT" to ref), status, AuthManager(MemAuthStore()), AssetSource { null })
        server.start()
        try {
            val c = URL("http://127.0.0.1:$port/api/login").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("password=deneme123".toByteArray()) }
            assertEquals(200, c.responseCode)
            val cookie = c.getHeaderField("Set-Cookie").substringBefore(';')
            fun get(path: String): Pair<Int, String> {
                val k = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                k.setRequestProperty("Cookie", cookie)
                val code = k.responseCode
                return code to ((if (code < 400) k.inputStream else k.errorStream)?.bufferedReader()?.readText() ?: "")
            }
            val q = "from=$start&to=${start + 1799}"
            val syms = Json.parseToJsonElement(get("/api/symbols").second).jsonObject
            assertEquals(2, syms["symbols"]!!.jsonArray.size)
            // Varsayılan ana sembol, ?sym= ile diğeri
            val s1 = Json.parseToJsonElement(get("/api/series?$q").second).jsonObject
            val s2 = Json.parseToJsonElement(get("/api/series?sym=nvdabusdt&$q").second).jsonObject
            assertEquals("SOXLBUSDT", s1["symbol"]!!.jsonPrimitive.content)
            assertEquals("NVDABUSDT", s2["symbol"]!!.jsonPrimitive.content)
            assertTrue(s2["p"]!!.jsonArray[0].jsonPrimitive.content.toDouble() > 100)
            assertEquals(404, get("/api/series?sym=YOKBUSDT&$q").first)
            assertEquals(200, get("/api/walls?sym=NVDABUSDT&$q").first)
            assertTrue(get("/api/csv?sym=NVDABUSDT&type=summary&$q").second.startsWith("zaman,"))
            // Karşılaştırma
            assertEquals(400, get("/api/compare?ref=SOXLBUSDT&$q").first)
            val (code, body) = get("/api/compare?ref=NVDABUSDT&$q")
            assertEquals(200, code)
            val cmp = Json.parseToJsonElement(body).jsonObject
            assertEquals("SOXLB", cmp["target"]!!.jsonPrimitive.content)
            assertEquals("NVDAB", cmp["ref"]!!.jsonPrimitive.content)
            assertEquals(2, cmp["segments"]!!.jsonArray[0].jsonObject["peakLag"]!!.jsonPrimitive.content.toInt())
            // Ek sembolün kendi analizi BTC'ye karşı ve kendi adıyla
            val an = Json.parseToJsonElement(get("/api/analysis?sym=NVDABUSDT&$q").second).jsonObject
            assertEquals("NVDAB", an["name"]!!.jsonPrimitive.content)
        } finally {
            server.stop()
        }
    }
}
