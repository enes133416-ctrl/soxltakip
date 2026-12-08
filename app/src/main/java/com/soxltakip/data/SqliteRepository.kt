package com.soxltakip.data

import android.database.Cursor
import com.soxltakip.collector.StoreQueries
import com.soxltakip.core.AggTrade
import com.soxltakip.core.GapRow
import com.soxltakip.core.Kline
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.WallCause
import com.soxltakip.core.WallEvent
import com.soxltakip.core.WallKind
import com.soxltakip.web.DataRepository

class SqliteRepository(private val db: Db, private val archive: Archive) : DataRepository, StoreQueries {

    private val r get() = db.readableDatabase

    private fun Cursor.dbl(i: Int) = if (isNull(i)) Double.NaN else getDouble(i)
    private fun a(vararg v: Any) = v.map { it.toString() }.toTypedArray()

    private val summarySelect = "ts,book_ok,best_bid,best_ask,mid,spread,bid_total,ask_total,imbalance,bid_05,ask_05,bid_1,ask_1,bid_2,ask_2," +
            "buy_vol,sell_vol,buy_cnt,sell_cnt,max_trade,max_trade_buy,last_price,btc_price,btc_buy_vol,btc_sell_vol"

    private fun Cursor.summary() = SummaryRow(
        ts = getLong(0), bookOk = getLong(1) != 0L,
        bestBid = dbl(2), bestAsk = dbl(3), mid = dbl(4), spread = dbl(5),
        bidTotal = dbl(6), askTotal = dbl(7), imbalance = dbl(8),
        bid05 = dbl(9), ask05 = dbl(10), bid1 = dbl(11), ask1 = dbl(12), bid2 = dbl(13), ask2 = dbl(14),
        buyVol = dbl(15).let { if (it.isNaN()) 0.0 else it }, sellVol = dbl(16).let { if (it.isNaN()) 0.0 else it },
        buyCnt = getInt(17), sellCnt = getInt(18), maxTrade = dbl(19).let { if (it.isNaN()) 0.0 else it },
        maxTradeBuy = getLong(20) != 0L, lastPrice = dbl(21),
        btcPrice = dbl(22), btcBuyVol = dbl(23).let { if (it.isNaN()) 0.0 else it }, btcSellVol = dbl(24).let { if (it.isNaN()) 0.0 else it }
    )

    override fun summaryRows(from: Long, to: Long): List<SummaryRow> {
        val out = ArrayList<SummaryRow>()
        forEachSummary(from, to) { out.add(it) }
        return out
    }

    override fun forEachSummary(from: Long, to: Long, fn: (SummaryRow) -> Unit) {
        r.rawQuery("SELECT $summarySelect FROM book_summary WHERE ts BETWEEN ? AND ? ORDER BY ts", a(from, to)).use { c ->
            while (c.moveToNext()) fn(c.summary())
        }
    }

    override fun summaryAgg(from: Long, to: Long, res: Int): List<SummaryRow> {
        val sql = "SELECT (ts/$res)*$res AS t, MAX(book_ok), AVG(best_bid), AVG(best_ask), AVG(mid), AVG(spread), AVG(bid_total), AVG(ask_total), AVG(imbalance)," +
                " AVG(bid_05), AVG(ask_05), AVG(bid_1), AVG(ask_1), AVG(bid_2), AVG(ask_2), SUM(buy_vol), SUM(sell_vol), SUM(buy_cnt), SUM(sell_cnt)," +
                " MAX(max_trade), 0, AVG(last_price), AVG(btc_price), SUM(btc_buy_vol), SUM(btc_sell_vol)" +
                " FROM book_summary WHERE ts BETWEEN ? AND ? GROUP BY t ORDER BY t"
        val out = ArrayList<SummaryRow>()
        r.rawQuery(sql, a(from, to)).use { c -> while (c.moveToNext()) out.add(c.summary()) }
        return out
    }

    override fun klines(symbol: String, fromMs: Long, toMs: Long): List<Kline> {
        val out = ArrayList<Kline>()
        r.rawQuery("SELECT open_time,o,h,l,c,v,qv,n,tbv FROM klines_1m WHERE sym=? AND open_time BETWEEN ? AND ? ORDER BY open_time",
            a(symbol, fromMs, toMs)).use { c ->
            while (c.moveToNext()) out.add(Kline(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getDouble(3), c.getDouble(4),
                c.getDouble(5), c.getDouble(6), c.getLong(7), c.getDouble(8)))
        }
        return out
    }

    override fun wallEvents(fromMs: Long, toMs: Long, limit: Int): List<WallEvent> {
        val out = ArrayList<WallEvent>()
        r.rawQuery("SELECT ts_ms,side,price_e8,kind,qty,prev_qty,cause,traded,mid FROM wall_events WHERE ts_ms BETWEEN ? AND ? ORDER BY ts_ms DESC LIMIT $limit",
            a(fromMs, toMs)).use { c ->
            while (c.moveToNext()) out.add(WallEvent(
                c.getLong(0), c.getInt(1), c.getLong(2),
                runCatching { WallKind.valueOf(c.getString(3)) }.getOrDefault(WallKind.APPEAR),
                c.dbl(4), c.dbl(5), runCatching { WallCause.valueOf(c.getString(6)) }.getOrDefault(WallCause.NONE),
                c.dbl(7), c.dbl(8)))
        }
        return out
    }

    private fun Cursor.trade() = AggTrade(getLong(0), getLong(2), getDouble(3), getLong(1), getLong(4) != 0L)

    override fun largeTrades(fromMs: Long, toMs: Long, limit: Int): List<AggTrade> {
        val out = ArrayList<AggTrade>()
        r.rawQuery("SELECT agg_id,ts_ms,price_e8,qty,buyer_maker FROM trades WHERE ts_ms BETWEEN ? AND ? ORDER BY qty DESC LIMIT $limit",
            a(fromMs, toMs)).use { c -> while (c.moveToNext()) out.add(c.trade()) }
        return out
    }

    override fun forEachTrade(fromMs: Long, toMs: Long, fn: (AggTrade) -> Unit) {
        r.rawQuery("SELECT agg_id,ts_ms,price_e8,qty,buyer_maker FROM trades WHERE ts_ms BETWEEN ? AND ? ORDER BY ts_ms, agg_id",
            a(fromMs, toMs)).use { c -> while (c.moveToNext()) fn(c.trade()) }
    }

    override fun gaps(from: Long, to: Long): List<GapRow> {
        val out = ArrayList<GapRow>()
        r.rawQuery("SELECT start_ts,end_ts,kind,reason,filled FROM gaps WHERE end_ts >= ? AND start_ts <= ? ORDER BY start_ts DESC LIMIT 1000",
            a(from, to)).use { c ->
            while (c.moveToNext()) out.add(GapRow(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3) ?: "", c.getLong(4)))
        }
        return out
    }

    override fun forEachSnapshot(from: Long, to: Long, fn: (Long, Double, ByteArray) -> Unit) {
        // Önce arşiv (eski günler), sonra veritabanı (bugün / henüz arşivlenmemiş)
        val minDb = r.rawQuery("SELECT MIN(ts) FROM book_snapshots", null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        if (minDb == null || from < minDb) archive.forEach(from, minOf(to, (minDb ?: (to + 1)) - 1), fn)
        var start = from
        while (start <= to) {
            val end = minOf(to, start + 3599)
            r.rawQuery("SELECT ts, mid, data FROM book_snapshots WHERE ts BETWEEN ? AND ? ORDER BY ts", a(start, end)).use { c ->
                while (c.moveToNext()) fn(c.getLong(0), c.dbl(1), c.getBlob(2))
            }
            start = end + 1
        }
    }

    override fun midRange(from: Long, to: Long): Pair<Double, Double>? =
        r.rawQuery("SELECT MIN(mid), MAX(mid) FROM book_summary WHERE ts BETWEEN ? AND ? AND book_ok=1", a(from, to)).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getDouble(0) to it.getDouble(1) else null
        }

    override fun logs(limit: Int): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        r.rawQuery("SELECT ts_ms, msg FROM logs ORDER BY id DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to (c.getString(1) ?: ""))
        }
        return out
    }

    // ---------------- StoreQueries
    private fun scalarLong(sql: String, vararg args: Any): Long? =
        r.rawQuery(sql, a(*args)).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    override fun lastAggId(): Long? = scalarLong("SELECT MAX(agg_id) FROM trades")
    override fun lastSummaryTs(): Long? = scalarLong("SELECT MAX(ts) FROM book_summary")
    override fun lastSummaryPrices(): Pair<Double, Double>? =
        r.rawQuery("SELECT last_price, btc_price FROM book_summary ORDER BY ts DESC LIMIT 1", null).use {
            if (it.moveToFirst()) it.dbl(0) to it.dbl(1) else null
        }
    override fun lastKlineOpen(symbol: String): Long? = scalarLong("SELECT MAX(open_time) FROM klines_1m WHERE sym=?", symbol)
    override fun countSummarySince(ts: Long): Long = scalarLong("SELECT COUNT(*) FROM book_summary WHERE ts >= ?", ts) ?: 0
    override fun countGapsSince(ts: Long): Long = scalarLong("SELECT COUNT(*) FROM gaps WHERE start_ts >= ?", ts) ?: 0
    override fun countLogsSince(tsMs: Long, prefix: String): Long =
        scalarLong("SELECT COUNT(*) FROM logs WHERE ts_ms >= ? AND msg LIKE ?", tsMs, "$prefix%") ?: 0

    fun pruneLogs(olderThanMs: Long) {
        db.writableDatabase.delete("logs", "ts_ms < ?", arrayOf(olderThanMs.toString()))
    }

    fun dbFileBytes(): Long {
        val f = java.io.File(db.readableDatabase.path)
        val wal = java.io.File(f.path + "-wal")
        return f.length() + (if (wal.exists()) wal.length() else 0)
    }
}
