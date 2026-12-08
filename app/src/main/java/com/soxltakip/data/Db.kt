package com.soxltakip.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Her ana sembol için ayrı veritabanı dosyası (WAL kipinde). */
class Db(context: Context, val symbol: String) :
    SQLiteOpenHelper(context, "veri_${symbol.lowercase()}.db", null, 1) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onOpen(db: SQLiteDatabase) {
        // PRAGMA'lar sorgu olarak çalıştırılmalı (bazıları sonuç döndürür)
        db.rawQuery("PRAGMA synchronous=NORMAL", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE book_summary(
            ts INTEGER PRIMARY KEY, book_ok INTEGER NOT NULL,
            best_bid REAL, best_ask REAL, mid REAL, spread REAL,
            bid_total REAL, ask_total REAL, imbalance REAL,
            bid_05 REAL, ask_05 REAL, bid_1 REAL, ask_1 REAL, bid_2 REAL, ask_2 REAL,
            buy_vol REAL, sell_vol REAL, buy_cnt INTEGER, sell_cnt INTEGER,
            max_trade REAL, max_trade_buy INTEGER, last_price REAL,
            btc_price REAL, btc_buy_vol REAL, btc_sell_vol REAL)""")
        db.execSQL("CREATE TABLE book_snapshots(ts INTEGER PRIMARY KEY, mid REAL, data BLOB NOT NULL)")
        db.execSQL("""CREATE TABLE wall_events(
            id INTEGER PRIMARY KEY AUTOINCREMENT, ts_ms INTEGER NOT NULL, side INTEGER NOT NULL,
            price_e8 INTEGER NOT NULL, kind TEXT NOT NULL, qty REAL, prev_qty REAL,
            cause TEXT, traded REAL, mid REAL)""")
        db.execSQL("CREATE INDEX ix_wall_ts ON wall_events(ts_ms)")
        db.execSQL("""CREATE TABLE trades(
            agg_id INTEGER PRIMARY KEY, ts_ms INTEGER NOT NULL, price_e8 INTEGER NOT NULL,
            qty REAL NOT NULL, buyer_maker INTEGER NOT NULL, src INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX ix_trades_ts ON trades(ts_ms)")
        db.execSQL("""CREATE TABLE klines_1m(
            sym TEXT NOT NULL, open_time INTEGER NOT NULL, o REAL, h REAL, l REAL, c REAL,
            v REAL, qv REAL, n INTEGER, tbv REAL, PRIMARY KEY(sym, open_time)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE gaps(
            id INTEGER PRIMARY KEY AUTOINCREMENT, start_ts INTEGER NOT NULL, end_ts INTEGER NOT NULL,
            kind TEXT NOT NULL, reason TEXT, filled INTEGER, created_ms INTEGER)""")
        db.execSQL("CREATE INDEX ix_gaps_start ON gaps(start_ts)")
        db.execSQL("CREATE TABLE logs(id INTEGER PRIMARY KEY AUTOINCREMENT, ts_ms INTEGER NOT NULL, msg TEXT)")
        db.execSQL("CREATE INDEX ix_logs_ts ON logs(ts_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
}
