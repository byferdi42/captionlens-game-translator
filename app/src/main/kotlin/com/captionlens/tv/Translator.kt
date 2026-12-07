// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.os.SystemClock
import android.util.Log
import com.ninotranslator.core.packs.PackKey
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import org.json.JSONArray

/**
 * Pakette olmayan cümleler için canlı çeviri (Google Çeviri'nin anahtarsız, resmî olmayan adresi). Çevrilen her cümle
 * dosyada saklanır; aynı cümle ikinci kez ağa gitmez. Adres yanıt vermezse bir süre denenmez.
 */
class Translator(private val file: File) {
    private val cache = HashMap<Long, String>()
    private val net = Executors.newSingleThreadExecutor { Thread(it, "cl-mt").apply { isDaemon = true } }
    @Volatile private var pausedUntil = 0L

    init {
        runCatching {
            if (file.isFile) file.forEachLine { l ->
                val tab = l.indexOf('\t')
                if (tab == 16) cache[java.lang.Long.parseUnsignedLong(l.substring(0, 16), 16)] = l.substring(17)
            }
        }
    }

    fun cached(canon: String): String? = synchronized(cache) { cache[PackKey.longOfCanonical(canon)] }

    /** [done] ağ iş parçacığında çağrılır; çeviri alınamadıysa null. */
    fun request(text: String, canon: String, done: (String?) -> Unit) {
        if (SystemClock.elapsedRealtime() < pausedUntil) { done(null); return }
        runCatching {
            net.execute {
                val t = try { fetch(text) } catch (e: Exception) {
                    Log.w(TAG, "çeviri alınamadı: $e")
                    pausedUntil = SystemClock.elapsedRealtime() + PAUSE_MS
                    null
                }
                if (t != null) {
                    val key = PackKey.longOfCanonical(canon)
                    synchronized(cache) { cache[key] = t }
                    runCatching { file.appendText(String.format("%016x", key) + "\t" + t + "\n") }
                }
                done(t)
            }
        }
    }

    private fun fetch(text: String): String? {
        val c = URL(ENDPOINT + URLEncoder.encode(text, "UTF-8")).openConnection() as HttpURLConnection
        c.connectTimeout = 3_000
        c.readTimeout = 3_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val parts = JSONArray(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray(0)
            val out = StringBuilder()
            for (i in 0 until parts.length()) out.append(parts.getJSONArray(i).optString(0, ""))
            return out.toString().replace('\n', ' ').replace('\t', ' ').trim().takeIf { it.isNotEmpty() }
        } finally {
            c.disconnect()
        }
    }

    fun close() { net.shutdownNow() }

    private companion object {
        const val TAG = "CaptionLens"
        const val PAUSE_MS = 8_000L
        const val ENDPOINT = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=tr&dt=t&q="
    }
}
