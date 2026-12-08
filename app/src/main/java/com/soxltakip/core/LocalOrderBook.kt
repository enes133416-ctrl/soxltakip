package com.soxltakip.core

import java.util.TreeMap

/**
 * Binance'in resmi "local order book" yöntemi:
 *  1. depth akışını aç, gelen olayları tamponla (ilk olayın U değerini not et)
 *  2. REST'ten snapshot al
 *  3. snapshot.lastUpdateId < ilk tamponlanan U ise 2. adıma dön (snapshot çok eski)
 *  4. u <= lastUpdateId olan tampon olaylarını at
 *  5. ilk uygulanan olay U <= lastUpdateId+1 <= u koşulunu sağlamalı
 *  6. sonraki her olayda U == önceki u + 1 olmalı; U > yerel id + 1 ise sıra bozulmuştur → yeniden senkron
 *  7. miktarı 0 olan seviye silinir.
 */
class LocalOrderBook(private val maxBuffer: Int = 50_000) {

    enum class State { WAITING_SNAPSHOT, SYNCED }
    enum class UpdateResult { BUFFERED, APPLIED, IGNORED_OLD, OUT_OF_SYNC }
    enum class SnapshotResult { OK, SNAPSHOT_TOO_OLD, OUT_OF_SYNC, NOT_WAITING }

    /** Alışlar: yüksek fiyattan düşüğe. */
    val bids: TreeMap<Long, Double> = TreeMap(Comparator.reverseOrder())
    /** Satışlar: düşük fiyattan yükseğe. */
    val asks: TreeMap<Long, Double> = TreeMap()

    var state: State = State.WAITING_SNAPSHOT
        private set
    var lastUpdateId: Long = -1
        private set
    var lastError: String? = null
        private set
    var outOfSyncCount: Int = 0
        private set
    var lastEventTime: Long = 0
        private set

    private val buffer = ArrayDeque<DepthUpdate>()

    val isSynced: Boolean get() = state == State.SYNCED
    val bufferedCount: Int get() = buffer.size
    val firstBufferedU: Long? get() = buffer.firstOrNull()?.firstId

    /** Yeni bir WebSocket oturumu için tamamen sıfırla. */
    fun reset() {
        bids.clear(); asks.clear(); buffer.clear()
        lastUpdateId = -1
        state = State.WAITING_SNAPSHOT
    }

    fun onUpdate(u: DepthUpdate): UpdateResult {
        lastEventTime = u.eventTime
        if (state == State.WAITING_SNAPSHOT) {
            buffer.addLast(u)
            while (buffer.size > maxBuffer) buffer.removeFirst()
            return UpdateResult.BUFFERED
        }
        return applyUpdate(u)
    }

    private fun applyUpdate(u: DepthUpdate): UpdateResult {
        if (u.lastId <= lastUpdateId) return UpdateResult.IGNORED_OLD
        if (u.firstId > lastUpdateId + 1) {
            lastError = "Sıra bozuldu: beklenen U <= ${lastUpdateId + 1}, gelen U=${u.firstId} u=${u.lastId}"
            outOfSyncCount++
            // Kitabı at; bu olay yeni dizinin ilk olayı olarak tamponlanır.
            bids.clear(); asks.clear(); buffer.clear()
            lastUpdateId = -1
            state = State.WAITING_SNAPSHOT
            buffer.addLast(u)
            return UpdateResult.OUT_OF_SYNC
        }
        for (l in u.bids) if (l.qty == 0.0) bids.remove(l.priceE8) else bids[l.priceE8] = l.qty
        for (l in u.asks) if (l.qty == 0.0) asks.remove(l.priceE8) else asks[l.priceE8] = l.qty
        lastUpdateId = u.lastId
        return UpdateResult.APPLIED
    }

    fun applySnapshot(s: DepthSnapshot): SnapshotResult {
        if (state != State.WAITING_SNAPSHOT) return SnapshotResult.NOT_WAITING
        val first = buffer.firstOrNull()
        if (first != null && s.lastUpdateId < first.firstId) {
            lastError = "Snapshot eski: lastUpdateId=${s.lastUpdateId} < ilk U=${first.firstId}"
            return SnapshotResult.SNAPSHOT_TOO_OLD
        }
        bids.clear(); asks.clear()
        for (l in s.bids) if (l.qty > 0) bids[l.priceE8] = l.qty
        for (l in s.asks) if (l.qty > 0) asks[l.priceE8] = l.qty
        lastUpdateId = s.lastUpdateId
        state = State.SYNCED
        val pending = ArrayList(buffer)
        buffer.clear()
        var firstApplied = true
        for ((idx, e) in pending.withIndex()) {
            if (e.lastId <= s.lastUpdateId) continue // 4. adım
            if (firstApplied) {
                firstApplied = false
                // 5. adım: U <= lastUpdateId+1 <= u
                if (!(e.firstId <= s.lastUpdateId + 1 && s.lastUpdateId + 1 <= e.lastId)) {
                    lastError = "İlk olay snapshot ile örtüşmüyor: U=${e.firstId} u=${e.lastId} snap=${s.lastUpdateId}"
                    outOfSyncCount++
                    bids.clear(); asks.clear(); lastUpdateId = -1
                    state = State.WAITING_SNAPSHOT
                    for (j in idx until pending.size) buffer.addLast(pending[j])
                    return SnapshotResult.OUT_OF_SYNC
                }
            }
            if (applyUpdate(e) == UpdateResult.OUT_OF_SYNC) {
                for (j in idx + 1 until pending.size) buffer.addLast(pending[j])
                return SnapshotResult.OUT_OF_SYNC
            }
        }
        return SnapshotResult.OK
    }

    fun bestBid(): Long? = if (bids.isEmpty()) null else bids.firstKey()
    fun bestAsk(): Long? = if (asks.isEmpty()) null else asks.firstKey()

    fun qtyAt(side: Int, priceE8: Long): Double =
        (if (side > 0) bids[priceE8] else asks[priceE8]) ?: 0.0

    /** Kitap tutarlı mı? (en iyi alış < en iyi satış) */
    fun isConsistent(): Boolean {
        val b = bestBid() ?: return true
        val a = bestAsk() ?: return true
        return b < a
    }
}
