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
        val repo = MemRepo()
        val synth = Synth(now - hist)
        repeat(hist) { repo.add(synth.step()) }
        val status = FakeStatus()
        val assetDir = File("src/main/assets/web")
        val server = WebServer(8000, repo, status, AuthManager(MemAuthStore()), AssetSource { n ->
            File(assetDir, n).takeIf { it.isFile }?.readBytes()
        })
        server.start()
        println("Geliştirme sunucusu: http://127.0.0.1:8000  (şifre deneme123)")
        val end = System.currentTimeMillis() + seconds!! * 1000
        runBlocking {
            while (System.currentTimeMillis() < end) {
                kotlinx.coroutines.delay(1000)
                val s = synth.step()
                repo.add(s)
                val r = s.row
                val sb = StringBuilder("{\"type\":\"tick\",\"row\":{\"t\":${r.ts}")
                fun f(n: String, v: Double) { sb.append(",\"$n\":"); Js.appendNum(sb, v, 6) }
                f("p", r.mid); f("btc", r.btcPrice); f("imb", r.imbalance)
                f("i05", (r.bid05 - r.ask05) / (r.bid05 + r.ask05)); f("i1", (r.bid1 - r.ask1) / (r.bid1 + r.ask1)); f("i2", (r.bid2 - r.ask2) / (r.bid2 + r.ask2))
                f("bid1", r.bid1); f("ask1", r.ask1); f("bid2", r.bid2); f("ask2", r.ask2); f("spread", r.spread)
                f("buy", r.buyVol); f("sell", r.sellVol); f("bbuy", r.btcBuyVol); f("bsell", r.btcSellVol)
                sb.append(",\"ok\":1,\"walls\":[]},\"status\":${status.statusJson()}}")
                status.flow.emit(sb.toString())
            }
        }
        server.stop()
    }
}
