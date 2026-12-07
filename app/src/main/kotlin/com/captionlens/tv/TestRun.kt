// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ninotranslator.mobile.service.VideoFrame
import java.io.File
import java.nio.ByteBuffer

/**
 * Tanı: bir klasördeki ekran görüntülerini gerçek okuyucudan geçirir ve sonucu dosyaya yazar.
 * `adb shell am start -n com.captionlens.tv/.MainActivity --es test <klasör>` ile başlatılır. Her görsel yayın boyutuna (1280x720)
 * indirilir; hem altyazı şeridi yolu (uygulamanın yaptığı) hem de tüm ekranın okunması denenir.
 */
object TestRun {
    fun start(context: Context, dir: File) {
        val app = context.applicationContext
        Thread({ runCatching { run(app, dir) }.onFailure { Log.w("CaptionLens", "test", it) } }, "cl-test").start()
    }

    private fun run(context: Context, dir: File) {
        val out = File(dir, "sonuc.txt")
        out.delete()
        val pack = Pack.open(File(context.filesDir, "gta6-tr.pack")) ?: return out.writeText("paket yok\n")
        val lookup = Lookup(pack)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val files = dir.listFiles { f -> f.name.endsWith(".jpg") || f.name.endsWith(".png") }?.sortedBy { it.name } ?: return
        for (f in files) {
            val src = BitmapFactory.decodeFile(f.path) ?: continue
            val bmp = Bitmap.createScaledBitmap(src, 1280, 720, true)
            val px = IntArray(1280 * 720)
            bmp.getPixels(px, 0, 1280, 0, 0, 1280, 720)
            val luma = ByteBuffer.allocateDirect(px.size)
            for (p in px) luma.put((((p shr 16 and 0xff) * 77 + (p shr 8 and 0xff) * 150 + (p and 0xff) * 29) shr 8).toByte())
            luma.rewind()

            var caption: String? = null
            val reader = Reader(lookup, null, Translator(File(context.cacheDir, "test-ceviri.tsv"))) { caption = it }
            reader.onFrame(VideoFrame(luma, 1280, 720, 1280, 0))
            val until = SystemClock.elapsedRealtime() + 6_000
            Thread.sleep(150)
            while ((!reader.idle || reader.waiting) && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
            Thread.sleep(100)
            reader.close()

            val t0 = SystemClock.elapsedRealtime()
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)))
            val ms = SystemClock.elapsedRealtime() - t0
            val sb = StringBuilder()
            sb.append("== ${f.name}\n")
            sb.append("şerit: ${caption?.replace('\n', '|') ?: "(yok)"}\n")
            var hits = 0
            val body = StringBuilder()
            for (b in text.textBlocks) {
                val t = lookup.find(b.text)
                if (t != null) hits++
                body.append(if (t != null) "  + " else "  - ").append(b.text.replace('\n', '|').take(150))
                if (t != null) body.append("  => ").append(t.replace('\n', '|').take(120))
                body.append('\n')
            }
            sb.append("tüm ekran: $ms ms, ${text.textBlocks.size} blok, pakette $hits\n").append(body)
            out.appendText(sb.toString())
        }
        out.appendText("BİTTİ\n")
    }
}
