// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.os.SystemClock
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ninotranslator.core.packs.PackKey
import com.ninotranslator.mobile.service.VideoFrame
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Tanı sayaçları (HUD). */
object Stats {
    @Volatile var frames = 0L
    @Volatile var ocrRuns = 0L
    @Volatile var skipped = 0L
    @Volatile var hits = 0L
    @Volatile var misses = 0L
    @Volatile var translated = 0L
    @Volatile var lastOcrMs = 0L
    @Volatile var frameSize = ""
    @Volatile var lastText = ""

    fun reset() {
        frames = 0; ocrRuns = 0; skipped = 0; hits = 0; misses = 0; translated = 0; lastOcrMs = 0; frameSize = ""; lastText = ""
    }
}

/** Ekranda yerinde gösterilecek çeviri: kutu, karenin oranı olarak (0..1). */
class ScreenItem(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val lines: Int)

/**
 * Kareden altyazı şeridini keser, okur ve pakette arar. Aynı anda tek okuma yürür; okuma sürerken gelen kareler
 * atılır. Tek bir NV21 arabelleği yeniden kullanılır, kare başına bellek ayrılmaz.
 */
class Reader(
    private val lookup: Lookup,
    private val journal: java.io.File? = null,
    private val translator: Translator? = null,
    private val onCaption: (String?) -> Unit,
) {
    // İlk karede kurulur: o sırada uygulama artık arka plandadır, okuyucu iş parçacıklarını o anki çekirdek sayısına göre açar.
    private val recognizer by lazy {
        Log.i(TAG, "okuyucu kuruluyor, çekirdek: ${Runtime.getRuntime().availableProcessors()}")
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "cl-ocr").apply { isDaemon = true } }
    private val busy = AtomicBoolean(false)
    @Volatile private var closed = false

    private var nv21 = ByteArray(0)
    private var small = ByteArray(0)

    /** Tüm ekran okuması (telefon, harita, menü): ekran durağanken çalışır, çeviriler yazının yerinde gösterilir. */
    @Volatile var onScreen: ((List<ScreenItem>) -> Unit)? = null
    private var nvFull = ByteArray(0)
    private var fsig = IntArray(FULL_X * FULL_Y)
    private var prevF = IntArray(FULL_X * FULL_Y)
    private val ocrF = IntArray(FULL_X * FULL_Y)
    private var hasPrevF = false
    private var hasOcrF = false
    private var movingStreak = 0
    private var lastFullAt = 0L
    @Volatile private var screenShown = false
    @Volatile private var bandWidth = 0
    @Volatile private var bandHeight = 0
    private var sig = IntArray(GRID_X * GRID_Y)
    private var prevSig = IntArray(GRID_X * GRID_Y)
    private var hasPrev = false
    private var lastOcrAt = 0L

    private var lastCanon = ""
    @Volatile private var lastShown: String? = null
    @Volatile private var lastSeenAt = 0L
    private var missStreak = 0
    /** Canlı çeviriye en son gönderilen cümle ve yanıtı beklenen cümle (anahtar biçiminde). */
    private var shownCanon = ""
    private var pendingFull = ""
    @Volatile private var pendingCanon: String? = null
    @Volatile private var emptyStreak = 0

    /** Kaynağın iş parçacığında çağrılır; [f] yalnız çağrı süresince geçerlidir. */
    fun onFrame(f: VideoFrame) {
        Stats.frames++
        if (closed || !busy.compareAndSet(false, true)) return
        var handed = false
        try {
            val screen = onScreen
            var still = false
            if (screen != null) {
                fullSignature(f, fsig)
                still = hasPrevF && near(fsig, prevF, STILL_DIFF)
                val swap = fsig; fsig = prevF; prevF = swap
                hasPrevF = true
                if (still) movingStreak = 0
                else if (++movingStreak >= 2 && screenShown) {
                    // Görüntü hareket ediyor: yerinde çizilen çeviriler artık yazının üstünde değil, kaldırılır.
                    screenShown = false
                    hasOcrF = false
                    screen(emptyList())
                }
            }
            val step = if (f.width > 1600) 2 else 1
            val x0 = (f.width * LEFT).toInt()
            val y0 = (f.height * TOP).toInt()
            val cw = (((f.width * RIGHT).toInt() - x0) / step) and 1.inv()
            val ch = (((f.height * BOTTOM).toInt() - y0) / step) and 1.inv()
            if (cw < 32 || ch < 32) return
            // Xbox hareketli sahnede çözünürlüğü düşürür (540p): harfler okunamayacak kadar küçülür, şerit 2 kat büyütülür.
            val up = f.height < UPSCALE_BELOW
            val w = if (up) cw * 2 else cw
            val h = if (up) ch * 2 else ch
            val size = w * h + w * h / 2
            if (nv21.size != size) {
                nv21 = ByteArray(size)
                java.util.Arrays.fill(nv21, w * h, size, 128.toByte())
                hasPrev = false
            }
            val buf = nv21
            val src = f.luma.duplicate()
            if (up) {
                if (small.size != cw * ch) small = ByteArray(cw * ch)
                val sm = small
                for (y in 0 until ch) {
                    src.position((y0 + y * step) * f.stride + x0)
                    if (step == 1) src.get(sm, y * cw, cw) else for (x in 0 until cw) sm[y * cw + x] = src.get((y0 + y * step) * f.stride + x0 + x * step)
                }
                for (y in 0 until h) {
                    val r0 = (y shr 1) * cw
                    val r1 = minOf((y shr 1) + (y and 1), ch - 1) * cw
                    var o = y * w
                    for (x in 0 until w) {
                        val c0 = x shr 1
                        val c1 = minOf(c0 + (x and 1), cw - 1)
                        buf[o++] = (((sm[r0 + c0].toInt() and 0xff) + (sm[r0 + c1].toInt() and 0xff) +
                            (sm[r1 + c0].toInt() and 0xff) + (sm[r1 + c1].toInt() and 0xff) + 2) shr 2).toByte()
                    }
                }
            } else if (step == 1) {
                for (y in 0 until h) {
                    src.position((y0 + y) * f.stride + x0)
                    src.get(buf, y * w, w)
                }
            } else {
                for (y in 0 until h) {
                    val row = (y0 + y * step) * f.stride + x0
                    var o = y * w
                    for (x in 0 until w) buf[o++] = src.get(row + x * step)
                }
            }
            Stats.frameSize = "${f.width}x${f.height} -> ${w}x$h"

            // Okuma pahalı (TV'nin bütün çekirdeklerini ~1 sn tutar): şeritteki parlak yazı deseni değişmediyse atlanır.
            signature(buf, w, h, sig)
            val now = SystemClock.elapsedRealtime()
            val unchanged = hasPrev && same(sig, prevSig)
            // Şerit değişmedi ve son okumada yazı vardı: altyazı hâlâ ekranda sayılır.
            if (unchanged && emptyStreak == 0) lastSeenAt = now
            // Altyazı bir süredir görülmediyse (oyunda kaybolmuş) ekrandaki çeviri de kaldırılır.
            if (lastShown != null && now - lastSeenAt > HOLD_MS) {
                runCatching { worker.execute { if (!closed && SystemClock.elapsedRealtime() - lastSeenAt > HOLD_MS) { pendingCanon = null; show(null) } } }
            }
            // Son okuma boş çıktıysa (altyazı kaybolmuş olabilir) beklemeden bir kez daha okunur.
            if (unchanged && now - lastOcrAt < FORCE_MS && !(emptyStreak > 0 && lastShown != null)) {
                Stats.skipped++
                if (screen != null && still && now - lastFullAt >= FULL_MIN_MS && (!hasOcrF || !near(prevF, ocrF, CHANGED_DIFF))) {
                    lastFullAt = now
                    System.arraycopy(prevF, 0, ocrF, 0, ocrF.size)
                    hasOcrF = true
                    handed = fullRead(f, now)
                }
                return
            }
            val t = sig; sig = prevSig; prevSig = t
            hasPrev = true
            lastOcrAt = now

            dump(buf, w, h, now)
            bandWidth = w
            bandHeight = h
            val image = InputImage.fromByteArray(buf, w, h, 0, InputImage.IMAGE_FORMAT_NV21)
            handed = true
            recognizer.process(image).addOnCompleteListener(worker) { task ->
                try {
                    if (!closed) {
                        Stats.ocrRuns++
                        Stats.lastOcrMs = SystemClock.elapsedRealtime() - now
                        if (task.isSuccessful) handle(task.result) else Log.w(TAG, "okuma başarısız", task.exception)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "okuma sonucu işlenemedi", t)
                } finally {
                    busy.set(false)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "kare işlenemedi", t)
        } finally {
            if (!handed) busy.set(false)
        }
    }

    private fun fullRead(f: VideoFrame, now: Long): Boolean {
        val w = f.width and 1.inv()
        val h = f.height and 1.inv()
        val size = w * h + w * h / 2
        if (nvFull.size != size) {
            nvFull = ByteArray(size)
            java.util.Arrays.fill(nvFull, w * h, size, 128.toByte())
        }
        val buf = nvFull
        val src = f.luma.duplicate()
        for (y in 0 until h) { src.position(y * f.stride); src.get(buf, y * w, w) }
        recognizer.process(InputImage.fromByteArray(buf, w, h, 0, InputImage.IMAGE_FORMAT_NV21)).addOnCompleteListener(worker) { task ->
            try {
                if (!closed && task.isSuccessful) handleFull(task.result, w, h, SystemClock.elapsedRealtime() - now)
            } catch (t: Throwable) {
                Log.w(TAG, "tüm ekran sonucu işlenemedi", t)
            } finally {
                busy.set(false)
            }
        }
        return true
    }

    private fun handleFull(result: Text, w: Int, h: Int, ms: Long) {
        val items = ArrayList<ScreenItem>()
        fun add(box: android.graphics.Rect?, text: String, lines: Int): Boolean {
            if (box == null || text.count { it.isLetter() } < 3) return false
            val tr = lookup.find(text) ?: return false
            // Çevirisi aslıyla aynı olan (özel ad vb.) yazının üstü örtülmez.
            if (PackKey.canonical(tr) != PackKey.canonical(text)) {
                items += ScreenItem(box.left / w.toFloat(), box.top / h.toFloat(), box.right / w.toFloat(), box.bottom / h.toFloat(), tr.replace('\n', ' '), lines)
            }
            return true
        }
        for (b in result.textBlocks) {
            val box = b.boundingBox ?: continue
            // Alt ortadaki yazı altyazı yolunun işidir (alt yazı olarak gösterilir); burada tekrar çizilmez.
            val cx = box.exactCenterX() / w
            val cy = box.exactCenterY() / h
            if (cy > TOP && cy < BOTTOM && abs(cx - 0.5f) < CENTER_TOLERANCE * (RIGHT - LEFT)) continue
            if (add(box, b.text.trim(), b.lines.size)) continue
            if (b.lines.size > 1) for (l in b.lines) add(l.boundingBox, l.text.trim(), 1)
        }
        Log.d(TAG, "tüm ekran ${ms}ms ${result.textBlocks.size} blok, ${items.size} çeviri")
        screenShown = items.isNotEmpty()
        onScreen?.invoke(items)
    }

    private fun fullSignature(f: VideoFrame, out: IntArray) {
        val cw = f.width / FULL_X
        val ch = f.height / FULL_Y
        val src = f.luma
        for (gy in 0 until FULL_Y) for (gx in 0 until FULL_X) {
            var sum = 0; var n = 0
            var y = gy * ch
            while (y < (gy + 1) * ch) {
                val row = y * f.stride
                var x = gx * cw
                while (x < (gx + 1) * cw) { sum += src.get(row + x).toInt() and 0xff; n++; x += 8 }
                y += 8
            }
            out[gy * FULL_X + gx] = if (n == 0) 0 else sum / n
        }
    }

    private fun near(a: IntArray, b: IntArray, perCell: Int): Boolean {
        var diff = 0
        for (i in a.indices) diff += abs(a[i] - b[i])
        return diff <= perCell * a.size
    }

    private fun handle(result: Text) {
        val lines = ArrayList<Pair<Int, String>>()
        val found = ArrayList<Triple<android.graphics.Rect?, String, Int>>()
        for (block in result.textBlocks) for (line in block.lines) {
            val text = line.text.trim()
            if (text.length < 2) continue
            // Altyazı ekranın yatay ortasına hizalıdır; tabela, harita, ipucu, tuş yazıları değildir: ortalı olmayan satır atılır.
            val box = line.boundingBox
            if (box != null && bandWidth > 0 && abs(box.exactCenterX() - bandWidth / 2f) > bandWidth * CENTER_TOLERANCE) continue
            found += Triple(box, text, if (box == null) 0 else boxed(box))
        }
        // Oyunda altyazı arka planı açıkken altyazı koyu bir kutunun içindedir: kutusu olmayan (oyun dünyasındaki) yazı atılır.
        // Karanlık sahnede kutu seçilemez (0): o zaman satır kabul edilir. Kutulu bir satıra bitişik satır da kabul edilir
        // (çok satırlı altyazıda kutu en geniş satıra göre çizilir).
        for (f in found) {
            val keep = when {
                f.third >= 0 -> true
                else -> found.any { o -> o.third > 0 && o.first != null && f.first != null &&
                    abs(o.first!!.centerY() - f.first!!.centerY()) < 2 * f.first!!.height() }
            }
            if (keep) lines += (f.first?.top ?: Int.MAX_VALUE) to f.second
        }
        lines.sortBy { it.first }
        val text = lines.joinToString("\n") { it.second }
        Log.d(TAG, "okundu ${Stats.lastOcrMs}ms ${lines.size} satır: ${text.replace('\n', '|').take(160)}")
        val canon = PackKey.canonical(text)
        if (canon.isEmpty()) {
            lastCanon = ""
            missStreak = 0
            if (++emptyStreak >= EMPTY_HIDE) { pendingCanon = null; show(null) }
            return
        }
        emptyStreak = 0
        if (canon == lastCanon) {
            if (lastShown == null) { if (++missStreak >= MISS_HIDE) show(null) } else lastSeenAt = SystemClock.elapsedRealtime()
            return
        }
        lastCanon = canon
        Stats.lastText = text.replace('\n', ' ').take(80)
        var tr = lookup.find(text)
        var mark = if (tr != null) '+' else '-'
        if (tr == null && translator != null) {
            val src = forTranslation(lines.map { it.second })
            val c = if (src == null) "" else PackKey.canonical(src)
            if (src != null && c.isNotEmpty()) {
                // Aynı altyazının biraz farklı okunmuş hâli: gösterilen ya da beklenen çeviri geçerli, yeniden istenmez.
                if ((lastShown != null && similar(canon, shownCanon)) || (pendingCanon != null && similar(canon, pendingFull))) {
                    missStreak = 0
                    lastSeenAt = SystemClock.elapsedRealtime()
                    return
                }
                val cached = translator.cached(c)
                if (cached != null) {
                    tr = cached
                    mark = '~'
                } else {
                    note('?', src)
                    pendingCanon = c
                    pendingFull = canon
                    // Önceki altyazı, yenisinin çevirisi gelene kadar ekranda kalır (boş kalmasın).
                    translator.request(src, c) { t ->
                        runCatching {
                            worker.execute {
                                if (closed || pendingCanon != c) return@execute
                                pendingCanon = null
                                if (t != null) { Stats.translated++; missStreak = 0; shownCanon = canon; show(t) } else show(null)
                            }
                        }
                    }
                    return
                }
            }
        }
        pendingCanon = null
        if (tr == null && lines.size > 1) {
            // Birden çok satır tek cümle olarak bulunamadıysa satırlar ayrı ayrı denenir.
            val parts = lines.mapNotNull { lookup.find(it.second) }
            if (parts.isNotEmpty()) tr = parts.joinToString("\n")
        }
        note(if (tr != null && mark == '-') '+' else mark, text)
        if (tr != null) {
            shownCanon = canon
            Stats.hits++
            missStreak = 0
            show(tr)
        } else {
            Stats.misses++
            Log.d(TAG, "pakette yok: ${Stats.lastText}")
            // Tek bozuk okuma altyazıyı silmesin: art arda ikinci kaçırmada gizlenir.
            if (++missStreak >= MISS_HIDE) show(null)
        }
    }

    /** Tanı günlüğü: okunan her yeni yazı, bulundu (+) / pakette yok (-) işaretiyle dosyaya eklenir. */
    private fun note(mark: Char, text: String) {
        val f = journal ?: return
        runCatching {
            if (f.length() > 512 * 1024) f.delete()
            val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            f.appendText("$time $mark ${text.replace('\n', '|')}\n")
        }
    }

    private var dumpAt = 0L
    private var dumpNo = 0

    /** Tanı: günlük klasöründe "dump" adlı dosya varsa okuyucunun gördüğü şerit 1,5 sn'de bir PGM olarak yazılır (son 40). */
    private fun dump(buf: ByteArray, w: Int, h: Int, now: Long) {
        val dir = journal?.parentFile ?: return
        if (now - dumpAt < 1_500) return
        dumpAt = now
        runCatching {
            if (!java.io.File(dir, "dump").exists()) return
            java.io.File(dir, "serit-${dumpNo++ % 40}.pgm").outputStream().use {
                it.write("P5\n$w $h\n255\n".toByteArray())
                it.write(buf, 0, w * h)
            }
        }
    }

    /**
     * Satırın iki yanında altyazı kutusunun kenarı var mı: kutunun içi (yazının hemen yanı) dışından belirgin koyuysa 1,
     * çevre zaten karanlıksa (ayırt edilemez) 0, çevre aydınlık ama kutu yoksa -1.
     */
    private fun boxed(box: android.graphics.Rect): Int {
        val w = bandWidth
        val h = bandHeight
        val buf = nv21
        if (w <= 0 || h <= 0 || buf.size < w * h) return 0
        val k = (box.height() / 24f).coerceIn(0.7f, 2.5f)
        val y0 = box.top.coerceIn(0, h - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, h)
        fun mean(xa: Int, xb: Int): Int {
            val a = xa.coerceIn(0, w); val b = xb.coerceIn(0, w)
            if (b - a < 2) return -1
            var sum = 0L; var n = 0
            var y = y0
            while (y < y1) { val row = y * w; for (x in a until b) { sum += buf[row + x].toInt() and 0xff; n++ }; y += 2 }
            return if (n == 0) -1 else (sum / n).toInt()
        }
        var pass = 0; var fail = 0
        val near = (5 * k).toInt(); val gap = (2 * k).toInt().coerceAtLeast(1); val far0 = (12 * k).toInt(); val far1 = (22 * k).toInt()
        for (side in 0..1) {
            val inside = if (side == 0) mean(box.left - near, box.left - gap) else mean(box.right + gap, box.right + near)
            val outside = if (side == 0) mean(box.left - far1, box.left - far0) else mean(box.right + far0, box.right + far1)
            if (inside < 0 || outside < BOX_MIN_OUTSIDE) continue
            if (inside * 100 < outside * BOX_RATIO) pass++ else fail++
        }
        return if (pass > 0) 1 else if (fail > 0) -1 else 0
    }

    private fun show(text: String?) {
        if (text != null) lastSeenAt = SystemClock.elapsedRealtime()
        if (text == lastShown) return
        lastShown = text
        onCaption(text)
    }

    /** Tanı için: okuma sürmüyor / canlı çeviri yanıtı beklenmiyor. */
    val idle: Boolean get() = !busy.get()
    val waiting: Boolean get() = pendingCanon != null

    fun close() {
        closed = true
        worker.execute { runCatching { recognizer.close() } }
        worker.shutdown()
    }

    private companion object {
        const val TAG = "CaptionLens"
        // Altyazı şeridi (karenin oranı): Nino'nun "Aşağıda" bölgesi.
        const val TOP = 0.62
        const val BOTTOM = 0.97
        const val LEFT = 0.14
        const val RIGHT = 0.86
        const val UPSCALE_BELOW = 700
        const val CENTER_TOLERANCE = 0.08f
        const val BOX_MIN_OUTSIDE = 60
        const val BOX_RATIO = 85
        const val GRID_X = 16
        const val GRID_Y = 6
        const val BRIGHT = 185
        const val MIN_DIFF = 40
        const val FORCE_MS = 3_000L
        const val MISS_HIDE = 2
        const val EMPTY_HIDE = 2
        const val HOLD_MS = 1_500L
        const val FULL_X = 16
        const val FULL_Y = 9
        const val STILL_DIFF = 2
        const val CHANGED_DIFF = 6
        const val FULL_MIN_MS = 1_200L

        /**
         * Parlak yazı imzası: ızgara hücrelerinde parlak (altyazı beyazı) piksel sayısı, her 2. pikselden.
         * Altyazı değişince sayılar belirgin değişir; koyu ve orta tonlu arka plan hareketi imzayı etkilemez.
         */
        fun signature(buf: ByteArray, w: Int, h: Int, out: IntArray) {
            val cw = w / GRID_X
            val ch = h / GRID_Y
            for (gy in 0 until GRID_Y) for (gx in 0 until GRID_X) {
                var n = 0
                var y = gy * ch
                while (y < (gy + 1) * ch) {
                    var x = gx * cw
                    val row = y * w
                    while (x < (gx + 1) * cw) { if ((buf[row + x].toInt() and 0xff) >= BRIGHT) n++; x += 2 }
                    y += 2
                }
                out[gy * GRID_X + gx] = n
            }
        }

        private val LONE_BAR = Regex("(?<![\\w|])[|l](?![\\w|])")
        private val L_APOSTROPHE = Regex("\\bl(?=['’](m|ll|ve|d)\\b)")
        private val INNER_O = Regex("(?<=[a-z])[O0](?=[a-z])")
        private const val TURKISH = "ğĞşŞıİöÖüÜçÇ"

        /**
         * Canlı çeviriye gidecek metin: altyazı olmayan satırlar (tamamı büyük harfli tuş ipuçları, Türkçe Xbox
         * bildirimleri) atılır, sık görülen okuma hataları düzeltilir. Çevrilecek bir şey kalmazsa null.
         */
        fun forTranslation(lines: List<String>): String? {
            val keep = lines.filter { l ->
                val letters = l.count { it.isLetter() }
                letters >= 3 && l.count { it.isLowerCase() } * 2 >= letters && l.none { it in TURKISH }
            }
            if (keep.isEmpty()) return null
            var s = keep.joinToString(" ")
            s = LONE_BAR.replace(s, "I")
            s = L_APOSTROPHE.replace(s, "I")
            s = INNER_O.replace(s, "o")
            s = s.replace(Regex("\\s+"), " ").trim()
            return s.takeIf { it.length in 3..400 }
        }

        /** İki okuma aynı altyazı mı: boşluksuz harf çiftlerinin çoğu ortaksa evet (okuma hatalarına ve boşluk kaymasına dayanıklı). */
        fun similar(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            val x = grams(a)
            val y = grams(b)
            if (x.isEmpty() || y.isEmpty()) return false
            val common = x.count { it in y }
            return common * 2 * 100 >= (x.size + y.size) * 60
        }

        private fun grams(s: String): Set<Int> {
            val out = HashSet<Int>()
            var prev = 0.toChar()
            for (ch in s) {
                if (ch == ' ') continue
                if (prev != 0.toChar()) out.add((prev.code shl 16) or ch.code)
                prev = ch
            }
            return out
        }

        fun same(a: IntArray, b: IntArray): Boolean {
            var diff = 0
            var total = 0
            for (i in a.indices) { diff += abs(a[i] - b[i]); total += maxOf(a[i], b[i]) }
            return diff <= maxOf(MIN_DIFF, total / 12)
        }
    }
}
