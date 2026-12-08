package com.soxltakip.data

import android.database.sqlite.SQLiteStatement
import com.soxltakip.collector.DataSink
import com.soxltakip.core.AggTrade
import com.soxltakip.core.GapRow
import com.soxltakip.core.Kline
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.WallEvent
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Toplu yazıcı: tüm yazmalar kuyruğa alınır, [flush] ile tek bir transaction içinde yazılır.
 */
class DbWriter(private val db: Db) : DataSink {

    private sealed class Op {
        class Summary(val r: SummaryRow, val replace: Boolean) : Op()
        class Snapshot(val ts: Long, val mid: Double, val blob: ByteArray) : Op()
        class Trade(val t: AggTrade, val rest: Boolean) : Op()
        class Wall(val e: WallEvent) : Op()
        class K(val sym: String, val k: Kline) : Op()
        class Gap(val g: GapRow) : Op()
        class Log(val ts: Long, val msg: String) : Op()
    }

    private val queue = ConcurrentLinkedQueue<Op>()
    private val pending = AtomicInteger()
    @Volatile var lastFlushMs = 0L
        private set
    @Volatile var lastError: String? = null
        private set

    val queued: Int get() = pending.get()

    private fun add(op: Op) { queue.add(op); pending.incrementAndGet() }

    override fun summary(row: SummaryRow, replace: Boolean) = add(Op.Summary(row, replace))
    override fun snapshot(ts: Long, mid: Double, blob: ByteArray) = add(Op.Snapshot(ts, mid, blob))
    override fun trade(t: AggTrade, fromRest: Boolean) = add(Op.Trade(t, fromRest))
    override fun wall(e: WallEvent) = add(Op.Wall(e))
    override fun kline(symbol: String, k: Kline) = add(Op.K(symbol, k))
    override fun gap(g: GapRow) = add(Op.Gap(g))
    override fun log(tsMs: Long, msg: String) = add(Op.Log(tsMs, msg))

    private fun SQLiteStatement.d(i: Int, v: Double) { if (v.isNaN() || v.isInfinite()) bindNull(i) else bindDouble(i, v) }

    private val summaryCols = "(ts,book_ok,best_bid,best_ask,mid,spread,bid_total,ask_total,imbalance,bid_05,ask_05,bid_1,ask_1,bid_2,ask_2," +
            "buy_vol,sell_vol,buy_cnt,sell_cnt,max_trade,max_trade_buy,last_price,btc_price,btc_buy_vol,btc_sell_vol) " +
            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"

    /** Kuyruktaki her şeyi tek transaction'da yazar. Yazılan işlem sayısını döner. */
    @Synchronized
    fun flush(maxOps: Int = 50_000): Int {
        if (queue.isEmpty()) return 0
        val w = db.writableDatabase
        val sumRep = w.compileStatement("INSERT OR REPLACE INTO book_summary $summaryCols")
        val sumIgn = w.compileStatement("INSERT OR IGNORE INTO book_summary $summaryCols")
        val snap = w.compileStatement("INSERT OR REPLACE INTO book_snapshots(ts,mid,data) VALUES(?,?,?)")
        val trade = w.compileStatement("INSERT OR IGNORE INTO trades(agg_id,ts_ms,price_e8,qty,buyer_maker,src) VALUES(?,?,?,?,?,?)")
        val wall = w.compileStatement("INSERT INTO wall_events(ts_ms,side,price_e8,kind,qty,prev_qty,cause,traded,mid) VALUES(?,?,?,?,?,?,?,?,?)")
        val kl = w.compileStatement("INSERT OR REPLACE INTO klines_1m(sym,open_time,o,h,l,c,v,qv,n,tbv) VALUES(?,?,?,?,?,?,?,?,?,?)")
        val gap = w.compileStatement("INSERT INTO gaps(start_ts,end_ts,kind,reason,filled,created_ms) VALUES(?,?,?,?,?,?)")
        val lg = w.compileStatement("INSERT INTO logs(ts_ms,msg) VALUES(?,?)")
        var n = 0
        w.beginTransactionNonExclusive()
        try {
            while (n < maxOps) {
                val op = queue.poll() ?: break
                pending.decrementAndGet()
                n++
                when (op) {
                    is Op.Summary -> {
                        val s = if (op.replace) sumRep else sumIgn
                        val r = op.r
                        s.clearBindings()
                        s.bindLong(1, r.ts); s.bindLong(2, if (r.bookOk) 1 else 0)
                        s.d(3, r.bestBid); s.d(4, r.bestAsk); s.d(5, r.mid); s.d(6, r.spread)
                        s.d(7, r.bidTotal); s.d(8, r.askTotal); s.d(9, r.imbalance)
                        s.d(10, r.bid05); s.d(11, r.ask05); s.d(12, r.bid1); s.d(13, r.ask1); s.d(14, r.bid2); s.d(15, r.ask2)
                        s.d(16, r.buyVol); s.d(17, r.sellVol); s.bindLong(18, r.buyCnt.toLong()); s.bindLong(19, r.sellCnt.toLong())
                        s.d(20, r.maxTrade); s.bindLong(21, if (r.maxTradeBuy) 1 else 0); s.d(22, r.lastPrice)
                        s.d(23, r.btcPrice); s.d(24, r.btcBuyVol); s.d(25, r.btcSellVol)
                        s.executeInsert()
                    }
                    is Op.Snapshot -> {
                        snap.clearBindings()
                        snap.bindLong(1, op.ts); snap.d(2, op.mid); snap.bindBlob(3, op.blob)
                        snap.executeInsert()
                    }
                    is Op.Trade -> {
                        val t = op.t
                        trade.bindLong(1, t.id); trade.bindLong(2, t.timeMs); trade.bindLong(3, t.priceE8)
                        trade.bindDouble(4, t.qty); trade.bindLong(5, if (t.buyerMaker) 1 else 0); trade.bindLong(6, if (op.rest) 1 else 0)
                        trade.executeInsert()
                    }
                    is Op.Wall -> {
                        val e = op.e
                        wall.clearBindings()
                        wall.bindLong(1, e.tsMs); wall.bindLong(2, e.side.toLong()); wall.bindLong(3, e.priceE8)
                        wall.bindString(4, e.kind.name); wall.d(5, e.qty); wall.d(6, e.prevQty)
                        wall.bindString(7, e.cause.name); wall.d(8, e.tradedQty); wall.d(9, e.mid)
                        wall.executeInsert()
                    }
                    is Op.K -> {
                        val k = op.k
                        kl.bindString(1, op.sym); kl.bindLong(2, k.openTime)
                        kl.bindDouble(3, k.open); kl.bindDouble(4, k.high); kl.bindDouble(5, k.low); kl.bindDouble(6, k.close)
                        kl.bindDouble(7, k.volume); kl.bindDouble(8, k.quoteVolume); kl.bindLong(9, k.trades); kl.bindDouble(10, k.takerBuyVolume)
                        kl.executeInsert()
                    }
                    is Op.Gap -> {
                        val g = op.g
                        gap.bindLong(1, g.startTs); gap.bindLong(2, g.endTs); gap.bindString(3, g.kind)
                        gap.bindString(4, g.reason); gap.bindLong(5, g.filledTrades); gap.bindLong(6, System.currentTimeMillis())
                        gap.executeInsert()
                    }
                    is Op.Log -> {
                        lg.bindLong(1, op.ts); lg.bindString(2, op.msg)
                        lg.executeInsert()
                    }
                }
            }
            w.setTransactionSuccessful()
            lastError = null
        } catch (e: Exception) {
            lastError = e.message
            throw e
        } finally {
            w.endTransaction()
            listOf(sumRep, sumIgn, snap, trade, wall, kl, gap, lg).forEach { it.close() }
        }
        lastFlushMs = System.currentTimeMillis()
        return n
    }
}
