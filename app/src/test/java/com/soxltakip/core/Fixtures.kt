package com.soxltakip.core

object Fixtures {
    fun text(name: String): String =
        Fixtures::class.java.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    fun lines(name: String): List<String> = text(name).lines().filter { it.isNotBlank() }

    /** Kaydedilmiş gerçek Binance akışından SOXLBUSDT depth olayları. */
    fun depthEvents(): List<DepthUpdate> = lines("ws_raw.jsonl").map { BinanceParser.parseStream(it) }
        .filterIsInstance<StreamMsg.Depth>().map { it.update }

    fun snapshot(): DepthSnapshot = BinanceParser.parseSnapshot(text("depth_snapshot.json"))
}
