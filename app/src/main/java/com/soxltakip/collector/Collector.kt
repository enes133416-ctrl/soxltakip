package com.soxltakip.collector

import com.soxltakip.core.AggTrade
import com.soxltakip.core.BookMetrics
import com.soxltakip.core.GapFill
import com.soxltakip.core.GapRow
import com.soxltakip.core.Js
import com.soxltakip.core.Kline
import com.soxltakip.core.LocalOrderBook
import com.soxltakip.core.SecondBuckets
import com.soxltakip.core.SnapshotCodec
import com.soxltakip.core.StreamMsg
import com.soxltakip.core.BinanceParser
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.TradeTape
import com.soxltakip.core.WallDetector
import com.soxltakip.core.WallEvent
import com.soxltakip.net.BinanceRest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * Binance WebSocket + REST veri toplayıcı.
 * Tüm durum (emir defteri, saniye kovaları, duvar takibi) tek bir iş parçacığında değiştirilir.
 */
class Collector(
    private val cfg: CollectorConfig,
    private val rest: BinanceRest,
    private val http: OkHttpClient,
    private val sink: DataSink,
    private val store: StoreQueries,
    private val onTick: (rowJson: String) -> Unit,
    private val logger: (String) -> Unit,
    private val wsBases: List<String> = DEFAULT_WS
) {
    companion object {
        val DEFAULT_WS = listOf(
            "wss://stream.binance.com:9443",
            "wss://stream.binance.com:443",
            "wss://data-stream.binance.vision"
        )
        const val RESYNC_LOG_PREFIX = "Emir defteri sırası bozuldu"
    }

    val state = CollectorState()

    private val stateExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "collector-state").apply { isDaemon = true } }
    private val stateCtx = stateExecutor.asCoroutineDispatcher()
    private val handler = CoroutineExceptionHandler { _, e -> log("Beklenmeyen hata: ${e.javaClass.simpleName}: ${e.message}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)

    private val sym = cfg.symbol.uppercase()
    private val btcSym = cfg.btcSymbol.uppercase()

    // --- yalnızca stateCtx içinde değişen alanlar ---
    private val book = LocalOrderBook()
    private val walls = WallDetector(cfg.wall)
    private val tape = TradeTape()
    private val soxlSec = SecondBuckets()
    private val btcSec = SecondBuckets()
    private var session = 0
    private var lastFinalized = 0L
    private var lastBtcPrice = Double.NaN
    private var lastSoxlPrice = Double.NaN
    private var bookGapStart: Long? = null
    private var bookGapReason = ""
    private var pendingBackfillFrom: Long? = null
    private var pendingBackfillKind = "baglanti"
    private var crossedSeconds = 0
    private var tickE8 = 1_000_000L
    /** Görülen en büyük aggTrade id (boşluk doldurma başlangıcı). */
    private var lastTradeId: Long? = null

    private val inbox = Channel<Pair<Int, String>>(Channel.UNLIMITED)
    @Volatile private var ws: WebSocket? = null
    /** Ağ değişince bekleme süresini atlayıp hemen yeniden bağlanmak için. */
    private val reconnectKick = Channel<Unit>(Channel.CONFLATED)
    private var snapshotJob: Job? = null

    private fun log(msg: String) {
        logger(msg)
        try { sink.log(System.currentTimeMillis(), msg) } catch (_: Exception) {}
    }

    private fun serverNow() = System.currentTimeMillis() + state.timeOffsetMs

    private fun localDayStart(): Long =
        LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond()

    fun start() {
        state.running = true
        state.startedAtMs = System.currentTimeMillis()
        scope.launch {
            withContext(stateCtx) { initFromStore() }
            launch(stateCtx) { consumeInbox() }
            launch { timeSyncOnce() }
            launch { tickLoop() }
            launch { wsLoop() }
            launch { periodic() }
        }
    }

    /**
     * Cihazın ağı değişti (Wi-Fi koptu/geldi, Tailscale VPN açıldı/kapandı). Eski soket sessizce
     * asılı kalabileceği için 30 sn beklemeden bağlantıyı yenile.
     */
    fun onNetworkChanged(reason: String) {
        if (!state.running) return
        log("Ağ değişti ($reason), WebSocket yenileniyor")
        reconnectKick.trySend(Unit)
        try { ws?.cancel() } catch (_: Exception) {}
    }

    fun stop() {
        state.running = false
        state.connected = false
        try { ws?.close(1000, "durduruldu") } catch (_: Exception) {}
        scope.cancel()
        inbox.close()
        stateExecutor.shutdown()
    }

    private fun initFromStore() {
        state.dayStart = localDayStart()
        state.recordsToday = store.countSummarySince(state.dayStart)
        state.gapsToday = store.countGapsSince(state.dayStart)
        state.resyncsToday = store.countLogsSince(state.dayStart * 1000, RESYNC_LOG_PREFIX)
        store.lastSummaryPrices()?.let { (p, b) -> lastSoxlPrice = p; lastBtcPrice = b }
        val nowSec = System.currentTimeMillis() / 1000
        val lastTs = store.lastSummaryTs()
        GapFill.startupGap(lastTs, nowSec)?.let {
            pendingBackfillFrom = it.first
            pendingBackfillKind = "servis"
            log("Servis kapalıyken veri kaçtı: ${it.last - it.first + 1} sn, bağlantıda tamamlanacak")
        }
        lastFinalized = maxOf(lastTs ?: 0L, nowSec - 2)
        lastTradeId = store.lastAggId()
        log("Toplayıcı başladı: $sym / $btcSym")
    }

    private suspend fun timeSyncOnce() {
        try {
            val t0 = System.currentTimeMillis()
            val server = rest.serverTime()
            val t1 = System.currentTimeMillis()
            state.timeOffsetMs = server - (t0 + t1) / 2
            state.restBase = rest.currentBase
        } catch (e: Exception) {
            log("Saat eşitlenemedi: ${e.message}")
        }
        try {
            rest.tickSizeE8(sym)?.let { t -> withContext(stateCtx) { tickE8 = t }; state.tickSize = t / 1e8 }
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ WebSocket
    private fun streamsPath(): String {
        val s = sym.lowercase(); val b = btcSym.lowercase()
        val own = listOf("$s@depth@100ms", "$s@aggTrade", "$s@kline_1s", "$s@kline_1m")
        val btc = if (cfg.fullBtc) listOf("$b@aggTrade", "$b@kline_1s", "$b@kline_1m") else listOf("$b@kline_1s")
        return (own + btc).joinToString("/")
    }

    private suspend fun wsLoop() {
        var attempt = 0
        var baseIdx = 0
        while (scope.isActive && state.running) {
            val url = wsBases[baseIdx % wsBases.size] + "/stream?streams=" + streamsPath()
            val (mySession, tradeIdBefore) = withContext(stateCtx) {
                session++
                book.reset(); walls.clear(); tape.clear()
                state.bookSynced = false
                session to lastTradeId
            }
            val opened = CompletableDeferred<Boolean>()
            val closed = CompletableDeferred<String>()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    state.connected = true
                    state.lastMsgMs = System.currentTimeMillis()
                    opened.complete(true)
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    state.lastMsgMs = System.currentTimeMillis()
                    inbox.trySend(mySession to text)
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    closed.complete("sunucu kapattı ($code $reason)")
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete("kapandı ($code)") }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    opened.complete(false)
                    closed.complete("hata: ${t.javaClass.simpleName} ${t.message ?: ""}".trim())
                }
            }
            state.wsUrl = url.substringBefore("/stream")
            ws = http.newWebSocket(Request.Builder().url(url).build(), listener)
            val ok = withTimeoutOrNull(20_000) { opened.await() } ?: false
            val openedAt = System.currentTimeMillis()
            if (ok) {
                log("WebSocket bağlandı: ${state.wsUrl}")
                state.reconnects++
                scope.launch { onConnected(tradeIdBefore) }
                // Bekçi: 30 sn mesaj gelmezse bağlantıyı yenile
                while (!closed.isCompleted && state.running) {
                    delay(5_000)
                    if (System.currentTimeMillis() - state.lastMsgMs > 30_000) {
                        ws?.cancel()
                        closed.complete("30 sn veri gelmedi")
                    }
                }
            } else {
                ws?.cancel()
                if (!closed.isCompleted) closed.complete("bağlanamadı")
            }
            val reason = closed.await()
            state.connected = false
            state.bookSynced = false
            withContext(stateCtx) {
                closeBookGap(lastFinalized)
                if (pendingBackfillFrom == null) { pendingBackfillFrom = lastFinalized + 1; pendingBackfillKind = "baglanti" }
                session++ // eski oturum mesajlarını yok say
            }
            if (!state.running) break
            log("WebSocket kesildi: $reason")
            state.lastError = "WebSocket: $reason"
            if (!ok) baseIdx++
            attempt = if (ok && System.currentTimeMillis() - openedAt > 60_000) 0 else attempt + 1
            val backoff = minOf(60_000L, 1_000L shl minOf(attempt, 6))
            withTimeoutOrNull(backoff) { reconnectKick.receive() }
        }
    }

    private suspend fun consumeInbox() {
        // stateCtx üzerinde çalışır
        for ((sess, text) in inbox) {
            if (sess != session) continue
            val msg = try { BinanceParser.parseStream(text) } catch (e: Exception) { continue }
            try { handle(msg) } catch (e: Exception) { log("Mesaj işleme hatası: ${e.message}") }
        }
    }

    private fun handle(msg: StreamMsg) {
        when (msg) {
            is StreamMsg.Depth -> if (msg.symbol == sym) {
                when (book.onUpdate(msg.update)) {
                    LocalOrderBook.UpdateResult.OUT_OF_SYNC -> {
                        state.bookSynced = false
                        state.resyncsToday++
                        log("$RESYNC_LOG_PREFIX, yeniden senkronize ediliyor: ${book.lastError}")
                        requestSnapshot(500)
                    }
                    LocalOrderBook.UpdateResult.BUFFERED -> requestSnapshot(1_000)
                    else -> {}
                }
            }
            is StreamMsg.Trade -> {
                val t = msg.trade
                if (msg.symbol == sym) {
                    soxlSec.add(t); tape.add(t)
                    if (lastTradeId == null || t.id > lastTradeId!!) lastTradeId = t.id
                    sink.trade(t, false)
                    lastSoxlPrice = t.price
                    state.lastPrice = t.price
                } else if (msg.symbol == btcSym) {
                    btcSec.add(t)
                }
            }
            is StreamMsg.KlineMsg -> {
                if (msg.interval == "1m" && msg.kline.closed) sink.kline(msg.symbol, msg.kline)
                if (msg.interval == "1s" && msg.symbol == btcSym) lastBtcPrice = msg.kline.close
            }
            is StreamMsg.Unknown -> {}
        }
    }

    /** Snapshot isteği (zaten sürüyorsa yenisi başlatılmaz). */
    private fun requestSnapshot(delayMs: Long) {
        if (snapshotJob?.isActive == true) return
        val mySession = session
        snapshotJob = scope.launch {
            delay(delayMs)
            var tries = 0
            while (isActive && tries < 30) {
                tries++
                val snap = try { rest.depth(sym, 5000) } catch (e: Exception) {
                    log("Snapshot alınamadı: ${e.message}"); delay(3_000); continue
                }
                val res = withContext(stateCtx) {
                    if (mySession != session) null else book.applySnapshot(snap)
                } ?: return@launch
                when (res) {
                    LocalOrderBook.SnapshotResult.OK -> {
                        state.bookSynced = true
                        log("Emir defteri senkronize edildi (lastUpdateId=${snap.lastUpdateId}, ${snap.bids.size}/${snap.asks.size} seviye)")
                        return@launch
                    }
                    LocalOrderBook.SnapshotResult.SNAPSHOT_TOO_OLD -> delay(1_000)
                    LocalOrderBook.SnapshotResult.OUT_OF_SYNC -> {
                        withContext(stateCtx) { state.resyncsToday++ }
                        log("$RESYNC_LOG_PREFIX (snapshot sonrası): ${book.lastError}")
                        delay(1_000)
                    }
                    LocalOrderBook.SnapshotResult.NOT_WAITING -> return@launch
                }
            }
        }
    }

    // ------------------------------------------------------------ saniyelik kayıt
    private suspend fun tickLoop() {
        while (scope.isActive && state.running) {
            val now = serverNow()
            val next = (now / 1000 + 1) * 1000 + 300
            delay(next - now)
            val sec = next / 1000 - 1
            withContext(stateCtx) {
                try { finalizeSecond(sec) } catch (e: Exception) { log("Kayıt hatası: ${e.message}") }
            }
        }
    }

    private fun finalizeSecond(sec: Long) {
        if (sec <= lastFinalized) return
        // Atlanan saniyeler (cihaz uykusu vb.) varsa kovaları temizlemek için sırayla geç
        lastFinalized = sec
        val dayStart = localDayStart()
        if (dayStart != state.dayStart) {
            state.dayStart = dayStart
            state.recordsToday = 0; state.gapsToday = 0; state.resyncsToday = 0; state.wallEventsToday = 0
        }
        val tb = soxlSec.take(sec)
        val bb = btcSec.take(sec)
        if (bb != null && !bb.lastPrice.isNaN()) lastBtcPrice = bb.lastPrice
        if (tb != null && !tb.lastPrice.isNaN()) lastSoxlPrice = tb.lastPrice
        state.lastBtc = lastBtcPrice
        if (!state.connected) return
        tape.prune(serverNow())

        var events: List<WallEvent> = emptyList()
        val synced = book.isSynced && book.bids.isNotEmpty() && book.asks.isNotEmpty()
        val row: SummaryRow
        if (synced && book.isConsistent()) {
            crossedSeconds = 0
            closeBookGap(sec - 1)
            val st = BookMetrics.stats(book.bids, book.asks)!!
            val (lb, la) = BookMetrics.levelsForSnapshot(book.bids, book.asks, cfg.bandPct, cfg.minLevels)
            sink.snapshot(sec, st.mid, SnapshotCodec.encode(lb, la, tickE8))
            events = walls.update(sec * 1000, lb, la, st.mid, book::qtyAt, tape)
            for (e in events) sink.wall(e)
            state.wallEventsToday += events.size
            state.lastImbalance = st.imbalance
            row = SummaryRow(
                ts = sec, bookOk = true, bestBid = st.bestBid, bestAsk = st.bestAsk, mid = st.mid, spread = st.spread,
                bidTotal = st.bidTotal, askTotal = st.askTotal, imbalance = st.imbalance,
                bid05 = st.bid05, ask05 = st.ask05, bid1 = st.bid1, ask1 = st.ask1, bid2 = st.bid2, ask2 = st.ask2,
                buyVol = tb?.buyVol ?: 0.0, sellVol = tb?.sellVol ?: 0.0, buyCnt = tb?.buyCnt ?: 0, sellCnt = tb?.sellCnt ?: 0,
                maxTrade = tb?.maxQty ?: 0.0, maxTradeBuy = tb?.maxIsBuy ?: false,
                lastPrice = lastSoxlPrice, btcPrice = lastBtcPrice,
                btcBuyVol = bb?.buyVol ?: 0.0, btcSellVol = bb?.sellVol ?: 0.0
            )
        } else {
            if (synced) {
                // Çapraz kitap (en iyi alış >= en iyi satış): 5 sn sürerse yeniden senkron
                crossedSeconds++
                if (crossedSeconds >= 5) {
                    crossedSeconds = 0
                    log("$RESYNC_LOG_PREFIX: kitap çaprazlandı (alış >= satış), yeniden senkron")
                    state.resyncsToday++
                    book.reset()
                    state.bookSynced = false
                    requestSnapshot(200)
                }
            }
            openBookGap(sec, book.lastError ?: "emir defteri senkronu bekleniyor")
            walls.clear()
            row = SummaryRow(
                ts = sec, bookOk = false,
                buyVol = tb?.buyVol ?: 0.0, sellVol = tb?.sellVol ?: 0.0, buyCnt = tb?.buyCnt ?: 0, sellCnt = tb?.sellCnt ?: 0,
                maxTrade = tb?.maxQty ?: 0.0, maxTradeBuy = tb?.maxIsBuy ?: false,
                lastPrice = lastSoxlPrice, btcPrice = lastBtcPrice,
                btcBuyVol = bb?.buyVol ?: 0.0, btcSellVol = bb?.sellVol ?: 0.0
            )
        }
        sink.summary(row, replace = true)
        state.recordsToday++
        state.lastRecordMs = System.currentTimeMillis()
        onTick(liveJson(row, events))
    }

    private fun openBookGap(sec: Long, reason: String) {
        if (bookGapStart == null) { bookGapStart = sec; bookGapReason = reason }
    }

    private fun closeBookGap(endSec: Long) {
        val s = bookGapStart ?: return
        bookGapStart = null
        if (endSec < s) return
        sink.gap(GapRow(s, endSec, "kitap", bookGapReason))
        state.gapsToday++
    }

    private fun liveJson(r: SummaryRow, events: List<WallEvent>): String {
        val sb = StringBuilder(512)
        sb.append("{\"t\":").append(r.ts)
        fun f(n: String, v: Double, d: Int) { sb.append(",\"").append(n).append("\":"); Js.appendNum(sb, v, d) }
        f("p", if (r.bookOk) r.mid else r.lastPrice, 6); f("btc", r.btcPrice, 2); f("imb", r.imbalance, 4)
        f("i05", if (r.bookOk) BookMetrics.imbalance(r.bid05, r.ask05) else Double.NaN, 4)
        f("i1", if (r.bookOk) BookMetrics.imbalance(r.bid1, r.ask1) else Double.NaN, 4)
        f("i2", if (r.bookOk) BookMetrics.imbalance(r.bid2, r.ask2) else Double.NaN, 4)
        f("bid1", r.bid1, 3); f("ask1", r.ask1, 3); f("bid2", r.bid2, 3); f("ask2", r.ask2, 3)
        f("spread", r.spread, 6); f("buy", r.buyVol, 4); f("sell", r.sellVol, 4)
        f("bbuy", r.btcBuyVol, 5); f("bsell", r.btcSellVol, 5)
        f("bb", r.bestBid, 6); f("ba", r.bestAsk, 6)
        sb.append(",\"ok\":").append(if (r.bookOk) 1 else 0)
        sb.append(",\"walls\":[")
        for ((i, e) in events.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"t\":").append(e.tsMs).append(",\"side\":").append(e.side).append(",\"price\":")
            Js.appendNum(sb, e.price, 8)
            sb.append(",\"kind\":\"").append(e.kind.name).append("\",\"kindTr\":").append(Js.quote(e.kind.tr))
            sb.append(",\"qty\":"); Js.appendNum(sb, e.qty, 3)
            sb.append(",\"prev\":"); Js.appendNum(sb, e.prevQty, 3)
            sb.append(",\"notional\":"); Js.appendNum(sb, e.notional, 0)
            sb.append(",\"cause\":\"").append(e.cause.name).append("\",\"causeTr\":").append(Js.quote(e.cause.tr))
            sb.append(",\"traded\":"); Js.appendNum(sb, e.tradedQty, 3)
            sb.append(",\"dist\":"); Js.appendNum(sb, e.distPct, 3)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    // ------------------------------------------------------------ boşluk doldurma
    private suspend fun onConnected(tradeIdBefore: Long?) {
        val (from, kind) = withContext(stateCtx) {
            val f = pendingBackfillFrom
            pendingBackfillFrom = null
            f to pendingBackfillKind
        }
        val nowSec = serverNow() / 1000
        state.backfillRunning = true
        try {
            val collected = ArrayList<AggTrade>()
            val filled = fillTradesById(tradeIdBefore, from?.let { it * 1000 }, collected)
            if (from != null && nowSec - 1 >= from) backfillSummaries(from, nowSec - 1, kind, collected, filled)
            klineCatchUp()
        } catch (e: Exception) {
            log("Boşluk doldurma hatası: ${e.message}")
        } finally {
            state.backfillRunning = false
        }
    }

    /** Son kaydedilen aggTrade id'sinden itibaren REST ile eksik işlemleri tamamlar. */
    private suspend fun fillTradesById(lastIdBefore: Long?, collectFromMs: Long?, collected: MutableList<AggTrade>): Long {
        val lastId = lastIdBefore ?: return 0
        var total = 0L
        val res = GapFill.fillTrades(rest.aggTradeSource(sym), lastId + 1, null) { page ->
            sink.trades(page, true)
            total += page.size
            if (collectFromMs != null) for (t in page) if (t.timeMs >= collectFromMs) collected.add(t)
        }
        if (res.count > 0) log("Kaçan ${res.count} işlem REST'ten tamamlandı (id ${lastId + 1}–${res.lastId})")
        return total
    }

    private suspend fun backfillSummaries(fromSec: Long, toSecIn: Long, kind: String, trades: List<AggTrade>, filled: Long) {
        val toSec = toSecIn
        val start = maxOf(fromSec, toSec - cfg.maxBackfillSec)
        val reason = if (kind == "servis") "servis kapalıydı" else "bağlantı kesildi"
        val soxl1s = ArrayList<Kline>()
        val btc1s = ArrayList<Kline>()
        if (toSec >= start) {
            GapFill.fetchKlines(rest.klineSource, sym, "1s", 1000, start * 1000, toSec * 1000) { soxl1s.addAll(it); delay(50) }
            if (cfg.fullBtc) GapFill.fetchKlines(rest.klineSource, btcSym, "1s", 1000, start * 1000, toSec * 1000) { btc1s.addAll(it); delay(50) }
        }
        val (p0, b0) = withContext(stateCtx) { lastSoxlPrice to (if (cfg.fullBtc) lastBtcPrice else Double.NaN) }
        val rows = GapFill.buildGapSummaries(start, toSec, trades, soxl1s, btc1s, p0, b0)
        for (r in rows) sink.summary(r, replace = false)
        sink.gap(GapRow(fromSec, toSec, kind, "$reason; emir defteri geçmişi alınamaz", filled))
        withContext(stateCtx) { state.gapsToday++ }
        log("Boşluk ${toSec - fromSec + 1} sn ($reason): ${rows.size} saniyelik satır REST'ten dolduruldu, emir defteri 'veri yok'")
    }

    /** 1 dakikalık mumları tamamlar; hiç yoksa son 30 günü çeker. */
    private suspend fun klineCatchUp() {
        val nowMs = serverNow()
        val endMs = (nowMs / 60_000 - 1) * 60_000
        for (s in if (cfg.fullBtc) listOf(sym, btcSym) else listOf(sym)) {
            val last = store.lastKlineOpen(s)
            val startMs = last?.plus(60_000) ?: (endMs - cfg.initialKlineDays * 24L * 3600 * 1000)
            if (startMs > endMs) continue
            val n = GapFill.fetchKlines(rest.klineSource, s, "1m", 60_000, startMs, endMs) { page ->
                for (k in page) sink.kline(s, k)
                delay(100)
            }
            if (n > 0 && (last == null || n > 5)) log("$s: $n adet 1 dk mum REST'ten alındı")
        }
    }

    private suspend fun periodic() {
        var i = 0L
        while (scope.isActive && state.running) {
            delay(60_000)
            i++
            if (i % 10 == 0L) {
                timeSyncOnce()
                if (state.connected) try { klineCatchUp() } catch (e: Exception) { log("Mum güncelleme hatası: ${e.message}") }
            }
        }
    }
}
