package com.soxltakip.data

import android.os.StatFs
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Ham seviye snapshot'larını gece gzip'li günlük dosyalara taşır, eski arşivi siler,
 * disk %85'i geçince en eski arşivi siler.
 * Dosya biçimi: gzip( tekrar: [long ts][double mid][int uzunluk][bayt] )
 */
class Archive(private val db: Db, val dir: File, private val log: (String) -> Unit) {

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    init { dir.mkdirs() }

    fun fileFor(day: LocalDate) = File(dir, "snap_${fmt.format(day)}.bin.gz")

    fun dayOf(file: File): LocalDate? = try {
        LocalDate.parse(file.name.removePrefix("snap_").removeSuffix(".bin.gz"), fmt)
    } catch (e: Exception) { null }

    fun files(): List<File> = (dir.listFiles { f -> f.name.startsWith("snap_") && f.name.endsWith(".bin.gz") } ?: emptyArray())
        .sortedBy { it.name }

    fun totalBytes(): Long = files().sumOf { it.length() }

    /** Bugünden önceki günlerin snapshot'larını arşivle ve tablodan sil. */
    fun archivePastDays(): Int {
        val todayStart = LocalDate.now(zone).atStartOfDay(zone).toEpochSecond()
        var archived = 0
        while (true) {
            val r = db.readableDatabase.rawQuery("SELECT MIN(ts) FROM book_snapshots WHERE ts < ?", arrayOf(todayStart.toString()))
            val minTs = r.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } ?: break
            val day = java.time.Instant.ofEpochSecond(minTs).atZone(zone).toLocalDate()
            val dayStart = day.atStartOfDay(zone).toEpochSecond()
            val dayEnd = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
            var target = fileFor(day)
            var k = 2
            while (target.exists()) { target = File(dir, "snap_${fmt.format(day)}_$k.bin.gz"); k++ }
            val tmp = File(dir, target.name + ".tmp")
            var count = 0
            DataOutputStream(BufferedOutputStream(GZIPOutputStream(FileOutputStream(tmp), 1 shl 16), 1 shl 16)).use { out ->
                var from = dayStart
                while (from < dayEnd) {
                    val to = minOf(from + 3600, dayEnd)
                    db.readableDatabase.rawQuery("SELECT ts, mid, data FROM book_snapshots WHERE ts >= ? AND ts < ? ORDER BY ts",
                        arrayOf(from.toString(), to.toString())).use { c ->
                        while (c.moveToNext()) {
                            val blob = c.getBlob(2)
                            out.writeLong(c.getLong(0))
                            out.writeDouble(if (c.isNull(1)) Double.NaN else c.getDouble(1))
                            out.writeInt(blob.size)
                            out.write(blob)
                            count++
                        }
                    }
                    from = to
                }
            }
            if (!tmp.renameTo(target)) { tmp.delete(); log("Arşiv dosyası yazılamadı: ${target.name}"); break }
            db.writableDatabase.delete("book_snapshots", "ts >= ? AND ts < ?", arrayOf(dayStart.toString(), dayEnd.toString()))
            log("Arşivlendi: ${target.name} ($count snapshot, ${target.length() / 1024} KB)")
            archived++
        }
        return archived
    }

    /** Saklama süresinden eski arşivleri sil. */
    fun applyRetention(days: Int): Int {
        val cutoff = LocalDate.now(zone).minusDays(days.toLong())
        var n = 0
        for (f in files()) {
            val d = dayOf(f.name.replace(Regex("_\\d+\\.bin\\.gz$"), ".bin.gz").let { File(dir, it) }) ?: continue
            if (d.isBefore(cutoff)) { if (f.delete()) { n++; log("Saklama süresi doldu, silindi: ${f.name}") } }
        }
        return n
    }

    fun diskUsedFraction(path: File = dir): Double {
        val st = StatFs(path.absolutePath)
        val total = st.totalBytes.toDouble()
        return if (total <= 0) 0.0 else 1.0 - st.availableBytes / total
    }

    /** Disk %85'i geçerse en eski arşivden başlayarak sil. */
    fun enforceDiskLimit(limit: Double = 0.85): Int {
        var n = 0
        while (diskUsedFraction() >= limit) {
            val oldest = files().firstOrNull() ?: break
            val size = oldest.length()
            if (!oldest.delete()) break
            n++
            log("Disk %${(limit * 100).toInt()} doldu: en eski arşiv silindi (${oldest.name}, ${size / 1024 / 1024} MB)")
        }
        return n
    }

    /** [from, to] aralığına düşen arşivlenmiş snapshot'ları sırayla okur. */
    fun forEach(from: Long, to: Long, fn: (Long, Double, ByteArray) -> Unit) {
        val fromDay = java.time.Instant.ofEpochSecond(from).atZone(zone).toLocalDate()
        val toDay = java.time.Instant.ofEpochSecond(to).atZone(zone).toLocalDate()
        for (f in files()) {
            val base = f.name.replace(Regex("_\\d+\\.bin\\.gz$"), ".bin.gz")
            val d = dayOf(File(dir, base)) ?: continue
            if (d.isBefore(fromDay) || d.isAfter(toDay)) continue
            try {
                DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(f), 1 shl 16), 1 shl 16)).use { inp ->
                    while (true) {
                        val ts = try { inp.readLong() } catch (e: EOFException) { break }
                        val mid = inp.readDouble()
                        val len = inp.readInt()
                        if (ts > to) break
                        val b = ByteArray(len)
                        inp.readFully(b) // skipBytes gzip akışında eksik atlayabilir
                        if (ts < from) continue
                        fn(ts, mid, b)
                    }
                }
            } catch (e: Exception) {
                log("Arşiv okunamadı: ${f.name}: ${e.message}")
            }
        }
    }
}
