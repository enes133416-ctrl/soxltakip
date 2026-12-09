package com.soxltakip.web

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Gömülü Ktor (CIO) sunucusu. Tüm arayüzlerde (0.0.0.0) dinler; Tailscale üzerinden erişilir.
 */
class WebServer(
    private val port: Int,
    repos: Map<String, DataRepository>,
    private val status: StatusProvider,
    private val auth: AuthManager,
    private val assets: AssetSource,
    private val onLog: (String) -> Unit = {}
) {
    /** Tek sembollü kullanım (testler). */
    constructor(port: Int, repo: DataRepository, status: StatusProvider, auth: AuthManager, assets: AssetSource, onLog: (String) -> Unit = {}) :
            this(port, mapOf(status.mainSymbol() to repo), status, auth, assets, onLog)

    private var engine: ApplicationEngine? = null
    /** Her sembol için ayrı API (kendi veritabanı ve önbelleği). */
    private val apis: Map<String, ApiJson> = repos.entries.associate { (k, r) -> k.uppercase() to ApiJson(r, status, k.uppercase()) }
    private val api: ApiJson = apis[status.mainSymbol().uppercase()] ?: apis.values.first()

    private fun apiFor(sym: String?): ApiJson? =
        if (sym.isNullOrBlank()) api else apis[sym.trim().uppercase()]

    /** ?sym= ile seçilen sembolün API'si; bilinmiyorsa 404 döner ve null verir. */
    private suspend fun ApplicationCall.symApi(): ApiJson? {
        val a = apiFor(request.queryParameters["sym"])
        if (a == null) json("{\"error\":\"Bilinmeyen sembol\"}", HttpStatusCode.NotFound)
        return a
    }

    private fun ApplicationCall.authed() = auth.check(request.cookies[AuthManager.COOKIE])

    private suspend fun ApplicationCall.json(body: String, code: HttpStatusCode = HttpStatusCode.OK) =
        respondText(body, ContentType.Application.Json, code)

    private suspend fun ApplicationCall.requireAuth(): Boolean {
        if (authed()) return true
        json("{\"error\":\"auth\"}", HttpStatusCode.Unauthorized)
        return false
    }

    private fun ApplicationCall.range(): Pair<Long, Long> {
        val now = System.currentTimeMillis() / 1000
        val to = request.queryParameters["to"]?.toLongOrNull() ?: now
        val from = request.queryParameters["from"]?.toLongOrNull() ?: (to - 3600)
        return if (from <= to) from to to else to to from
    }

    private fun contentType(name: String): ContentType = when (name.substringAfterLast('.', "")) {
        "html" -> ContentType.Text.Html.withParameter("charset", "utf-8")
        "js" -> ContentType.Application.JavaScript
        "css" -> ContentType.Text.CSS
        "json" -> ContentType.Application.Json
        "svg" -> ContentType.Image.SVG
        "png" -> ContentType.Image.PNG
        "ico" -> ContentType("image", "x-icon")
        "txt" -> ContentType.Text.Plain
        else -> ContentType.Application.OctetStream
    }

    private suspend fun ApplicationCall.asset(name: String) {
        if (!Regex("[A-Za-z0-9._-]+").matches(name)) { respondText("Bulunamadı", status = HttpStatusCode.NotFound); return }
        val bytes = withContext(Dispatchers.IO) { assets.open(name) }
        if (bytes == null) { respondText("Bulunamadı", status = HttpStatusCode.NotFound); return }
        if (name.endsWith(".min.js")) response.header(HttpHeaders.CacheControl, "public, max-age=604800")
        else response.header(HttpHeaders.CacheControl, "no-cache")
        respondBytes(bytes, contentType(name))
    }

    fun start() {
        if (engine != null) return
        engine = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            install(WebSockets) {
                pingPeriodMillis = 20_000
                timeoutMillis = 60_000
            }
            // Tailscale (özellikle DERP rölesi) üzerinden aktarımı küçültür
            install(Compression) {
                gzip { minimumSize(1024) }
            }
            routing {
                get("/") { call.asset("index.html") }
                get("/{file}") { call.asset(call.parameters["file"] ?: "") }

                get("/api/me") { call.json("{\"auth\":${call.authed()},\"symbol\":${com.soxltakip.core.Js.quote(status.mainSymbol())}}") }
                post("/api/login") {
                    val pw = call.receiveParameters()["password"] ?: ""
                    when (val r = auth.login(pw)) {
                        is AuthManager.LoginResult.Ok -> {
                            call.response.cookies.append(
                                name = AuthManager.COOKIE, value = r.token,
                                maxAge = AuthManager.TTL_MS / 1000, path = "/", httpOnly = true
                            )
                            call.json("{\"ok\":true}")
                        }
                        is AuthManager.LoginResult.Wrong -> call.json("{\"error\":\"Şifre yanlış\"}", HttpStatusCode.Unauthorized)
                        is AuthManager.LoginResult.Locked -> call.json("{\"error\":\"Çok fazla deneme. ${r.seconds} sn bekleyin.\"}", HttpStatusCode.TooManyRequests)
                        is AuthManager.LoginResult.NoPassword -> call.json("{\"error\":\"Şifre henüz tabletten belirlenmedi.\"}", HttpStatusCode.Forbidden)
                    }
                }
                post("/api/logout") {
                    auth.logout(call.request.cookies[AuthManager.COOKIE])
                    call.response.cookies.append(name = AuthManager.COOKIE, value = "", maxAge = 0L, path = "/")
                    call.json("{\"ok\":true}")
                }
                get("/api/status") { if (call.requireAuth()) call.json(status.statusJson()) }
                get("/api/series") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    val priceOnly = call.request.queryParameters["cols"] == "p"
                    call.json(withContext(Dispatchers.IO) { a.series(f, t, priceOnly) })
                }
                get("/api/klines") {
                    if (!call.requireAuth()) return@get
                    val (f, t) = call.range()
                    val q = call.request.queryParameters["sym"]
                    // sym=btc → BTC mumları (ana veritabanında); aksi halde o sembolün kendi mumları
                    val a = if (q == "btc") api else (call.symApi() ?: return@get)
                    val sym = if (q == "btc") status.btcSymbol() else a.symbol
                    call.json(withContext(Dispatchers.IO) { a.klines(sym, f * 1000, t * 1000) })
                }
                get("/api/walls") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.walls(f * 1000, t * 1000 + 999) })
                }
                get("/api/trades/large") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.largeTrades(f * 1000, t * 1000 + 999) })
                }
                get("/api/gaps") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.gaps(f, t) })
                }
                get("/api/heatmap") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.heatmap(f, t) })
                }
                get("/api/analysis") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.analysis(f, t) })
                }
                get("/api/symbols") {
                    if (!call.requireAuth()) return@get
                    val list = status.symbols().filter { apis.containsKey(it.uppercase()) }
                    call.json("{\"main\":${com.soxltakip.core.Js.quote(api.symbol)},\"btc\":${com.soxltakip.core.Js.quote(status.btcSymbol())},\"symbols\":[" +
                            list.joinToString(",") { com.soxltakip.core.Js.quote(it.uppercase()) } + "]}")
                }
                get("/api/compare") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val ref = apiFor(call.request.queryParameters["ref"])
                    if (ref == null || ref === a) { call.json("{\"error\":\"Geçersiz karşılaştırma sembolü\"}", HttpStatusCode.BadRequest); return@get }
                    val (f, t) = call.range()
                    call.json(withContext(Dispatchers.IO) { a.compare(ref, f, t) })
                }
                get("/api/logs") { if (call.requireAuth()) call.json(withContext(Dispatchers.IO) { api.logs() }) }
                get("/api/csv") {
                    if (!call.requireAuth()) return@get
                    val a = call.symApi() ?: return@get
                    val (f, t) = call.range()
                    val type = call.request.queryParameters["type"] ?: "summary"
                    call.response.header(HttpHeaders.ContentDisposition,
                        "attachment; filename=\"${a.symbol}_${type}_${f}_$t.csv\"")
                    call.respondTextWriter(ContentType.Text.CSV.withParameter("charset", "utf-8")) {
                        a.csv(type, f, t, this)
                    }
                }
                webSocket("/ws/live") {
                    if (!call.authed()) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "auth"))
                        return@webSocket
                    }
                    status.live.collect { send(Frame.Text(it)) }
                }
            }
        }.also {
            it.start(wait = false)
            onLog("Web sunucusu başladı: port $port")
        }
    }

    fun stop() {
        engine?.stop(500, 1500)
        engine = null
    }
}
