// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.util.JsonReader
import android.util.JsonToken
import com.ninotranslator.core.packs.PackKey
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.GZIPInputStream

/**
 * Çeviri paketi: 64 bit anahtar -> Türkçe satır. Dosya belleğe eşlenir (mmap), Java yığınına hiçbir şey yüklenmez;
 * arama, eşlenen dosyanın üstünde ikili aramadır.
 *
 * Dosya biçimi (büyük uçlu): MAGIC, n, n adet sıralı (işaretsiz) anahtar, n+1 adet değer konumu, UTF-8 değerler.
 */
class Pack private constructor(private val map: ByteBuffer, val size: Int) {
    private val keysAt = HEADER
    private val offsAt = HEADER + size * 8
    private val valsAt = offsAt + (size + 1) * 4

    fun get(key: Long): String? {
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = java.lang.Long.compareUnsigned(map.getLong(keysAt + mid * 8), key)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> return value(mid)
            }
        }
        return null
    }

    private fun value(i: Int): String {
        val a = map.getInt(offsAt + i * 4)
        val b = map.getInt(offsAt + (i + 1) * 4)
        val bytes = ByteArray(b - a)
        val d = map.duplicate()
        d.position(valsAt + a)
        d.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    companion object {
        private const val MAGIC = 0x43504C31 // "CPL1"
        private const val HEADER = 8
        private val TAG = Regex("<[^<>]*>")
        private val SPACES = Regex("\\s+")

        fun open(file: File): Pack? {
            if (!file.isFile || file.length() < HEADER) return null
            return try {
                RandomAccessFile(file, "r").use { raf ->
                    val buf = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                    if (buf.getInt(0) != MAGIC) return null
                    val n = buf.getInt(4)
                    if (n <= 0 || HEADER.toLong() + n * 8L + (n + 1) * 4L > raf.length()) return null
                    Pack(buf, n)
                }
            } catch (e: Exception) {
                null
            }
        }

        /**
         * Nino havuz paketini (gzip'li JSON, `entries`: 16 haneli anahtar -> Türkçe) akış hâlinde okuyup [out]'a
         * yazar. Satır sayısını döndürür.
         */
        fun build(gz: InputStream, out: File): Int {
            val valsTmp = File(out.parentFile, out.name + ".vals")
            val outTmp = File(out.parentFile, out.name + ".tmp")
            var keys = LongArray(1 shl 17)
            var starts = IntArray(1 shl 17)
            var lens = IntArray(1 shl 17)
            var n = 0
            var pos = 0
            try {
                BufferedOutputStream(FileOutputStream(valsTmp), 65_536).use { vo ->
                    JsonReader(InputStreamReader(GZIPInputStream(gz, 65_536), Charsets.UTF_8)).use { r ->
                        r.beginObject()
                        while (r.hasNext()) {
                            if (r.nextName() != "entries" || r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                            r.beginObject()
                            while (r.hasNext()) {
                                val k = PackKey.parse(r.nextName())
                                if (r.peek() != JsonToken.STRING) { r.skipValue(); continue }
                                val v = SPACES.replace(TAG.replace(r.nextString(), ""), " ").trim()
                                if (k == null || v.isEmpty()) continue
                                val b = v.toByteArray(Charsets.UTF_8)
                                if (n == keys.size) {
                                    keys = keys.copyOf(n * 2); starts = starts.copyOf(n * 2); lens = lens.copyOf(n * 2)
                                }
                                keys[n] = k; starts[n] = pos; lens[n] = b.size; n++
                                vo.write(b)
                                pos += b.size
                            }
                            r.endObject()
                        }
                        r.endObject()
                    }
                }
                if (n == 0) throw IllegalStateException("pakette satır yok")
                // İşaretsiz sıralama; aynı anahtarda sonra gelen kazanır.
                val k = keys
                val sorted = (0 until n).sortedWith { a, b ->
                    val c = java.lang.Long.compareUnsigned(k[a], k[b])
                    if (c != 0) c else a.compareTo(b)
                }
                val order = IntArray(n)
                var m = 0
                for (i in sorted.indices) {
                    if (i + 1 < sorted.size && k[sorted[i + 1]] == k[sorted[i]]) continue
                    order[m++] = sorted[i]
                }
                DataOutputStream(BufferedOutputStream(FileOutputStream(outTmp), 65_536)).use { o ->
                    o.writeInt(MAGIC)
                    o.writeInt(m)
                    for (i in 0 until m) o.writeLong(keys[order[i]])
                    var off = 0
                    for (i in 0 until m) { o.writeInt(off); off += lens[order[i]] }
                    o.writeInt(off)
                    RandomAccessFile(valsTmp, "r").use { raf ->
                        val vm = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                        var buf = ByteArray(1024)
                        for (i in 0 until m) {
                            val len = lens[order[i]]
                            if (len > buf.size) buf = ByteArray(len * 2)
                            vm.position(starts[order[i]])
                            vm.get(buf, 0, len)
                            o.write(buf, 0, len)
                        }
                    }
                }
                if (!outTmp.renameTo(out)) throw IllegalStateException("paket dosyası yazılamadı")
                return m
            } finally {
                valsTmp.delete()
                outTmp.delete()
            }
        }
    }
}
