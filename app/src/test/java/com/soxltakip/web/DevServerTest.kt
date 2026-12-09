package com.soxltakip.web

import com.soxltakip.core.Js
import com.soxltakip.core.Synth
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Masaüstünde dashboard'u sentetik veriyle denemek için:
 *   ./gradlew :app:testDebugUnitTest --tests '*DevServerTest*' -Pdevserver=600
 * http://127.0.0.1:8000 (şifre: deneme123). Normal test çalıştırmasında atlanır.
 */
class DevServerTest {
    @Test
    fun runDevServer() {
        val seconds = (System.getProperty("devserver") ?: "").toLongOrNull()
        assumeTrue(seconds != null && seconds > 0)
        val now = System.currentTimeMillis() / 1000
        val hist = 2 * 3600
        // Üç sembol aynı BTC yolunu paylaşır: NVDAB 1 sn, QQQB 2 sn, SOXLB 3 sn gecikmeyle izler
        data class M(val sym: String, val synth: Synth, val repo: MemRepo = MemRepo())
        val ms = listOf(
            M("SOXLBUSDT", Synth(now - hist, beta = 1.5, lag = 3, seed = 42, btcSeed = 7)),
            M("NVDABUSDT", Synth(now - hist, beta = 1.0, lag = 1, seed = 43, btcSeed = 7, v0 = 130.0)),
            M("QQQBUSDT", Synth(now - hist, beta = 0.6, lag = 2, seed = 44, btcSeed = 7, v0 = 648.0))
        )
        repeat(hist) { ms.forEach { m -> m.repo.add(m.synth.step()) } }
        val last = HashMap<String, Double>()
        val status = FakeStatus(syms = ms.map { it.sym }, extraJson = {
            ",\"markets\":[" + ms.mapIndexed { i, m ->
                "{\"symbol\":\"${m.sym}\",\"short\":\"${m.sym.removeSuffix("USDT")}\",\"main\":${i == 0},\"connected\":true,\"bookSynced\":${i != 2 || (System.currentTimeMillis() / 10000) % 2 == 0L},\"lastDataAgeSec\":0,\"price\":${last[m.sym] ?: "null"},\"resyncsToday\":0,\"gapsToday\":0,\"recordsToday\":7200,\"backfill\":false}"
            }.joinToString(",") + "]"
        })
        val assetDir = File("src/main/assets/web")
        val server = WebServer(8000, ms.associate { it.sym to (it.repo as DataRepository) }, status, AuthManager(MemAuthStore()), AssetSource { n ->
            File(assetDir, n).takeIf { it.isFile }?.readBytes()
        })
        server.start()
        println("Geliştirme sunucusu: http://127.0.0.1:8000  (şifre deneme123)")
        val end = System.currentTimeMillis() + seconds!! * 1000
        runBlocking {
            while (System.currentTimeMillis() < end) {
                kotlinx.coroutines.delay(1000)
                for ((i, m) in ms.withIndex()) {
                    val s = m.synth.step()
                    m.repo.add(s)
                    val r = s.row
                    last[m.sym] = r.mid
                    val sb = StringBuilder("{\"type\":\"tick\",\"sym\":\"${m.sym}\",\"row\":{\"t\":${r.ts}")
                    fun f(n: String, v: Double) { sb.append(",\"$n\":"); Js.appendNum(sb, v, 6) }
                    f("p", r.mid); f("btc", r.btcPrice); f("imb", r.imbalance)
                    f("i05", (r.bid05 - r.ask05) / (r.bid05 + r.ask05)); f("i1", (r.bid1 - r.ask1) / (r.bid1 + r.ask1)); f("i2", (r.bid2 - r.ask2) / (r.bid2 + r.ask2))
                    f("bid1", r.bid1); f("ask1", r.ask1); f("bid2", r.bid2); f("ask2", r.ask2); f("spread", r.spread)
                    f("buy", r.buyVol); f("sell", r.sellVol); f("bbuy", r.btcBuyVol); f("bsell", r.btcSellVol)
                    sb.append(",\"ok\":1,\"walls\":[]}")
                    if (i == 0) sb.append(",\"status\":${status.statusJson()}")
                    sb.append('}')
                    status.flow.emit(sb.toString())
                }
            }
        }
        server.stop()
    }
}
