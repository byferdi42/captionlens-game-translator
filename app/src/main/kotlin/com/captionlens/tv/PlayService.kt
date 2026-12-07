// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.TextView
import com.ninotranslator.mobile.data.XboxConsole
import com.ninotranslator.mobile.service.SourceState
import com.ninotranslator.mobile.xbox.XboxStreamSource
import java.io.File

/**
 * Arka planda çalışır: Xbox yayınını yalnız okumak için izler, Türkçe altyazıyı ekranda o an ne varsa (TV'nin kendi
 * HDMI ekranı) onun üstüne çizer. Pencereler odak ve tuş almaz; kumanda ve oyun etkilenmez.
 */
class PlayService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var caption: TextView? = null
    private var hud: TextView? = null
    private var screen: ScreenView? = null
    private var source: XboxStreamSource? = null
    private var reader: Reader? = null
    private var translator: Translator? = null
    private var statsOn = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification())
        if (source == null && !begin()) { stopSelf(); return START_NOT_STICKY }
        val prefs = getSharedPreferences("captionlens", Context.MODE_PRIVATE)
        setStats(prefs.getBoolean("hud", false))
        setScreen(prefs.getBoolean("screen", false))
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "CaptionLens", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.icon)
            .setContentTitle("CaptionLens çalışıyor")
            .setContentText("Türkçe altyazı gösteriliyor")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun px(fraction: Double) = (resources.displayMetrics.heightPixels * fraction).toInt()

    private fun overlay(view: View, gravity: Int, x: Int, y: Int, fill: Boolean = false): Boolean {
        val size = if (fill) android.view.ViewGroup.LayoutParams.MATCH_PARENT else WRAP_CONTENT
        val p = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = gravity; p.x = x; p.y = y
        return try { wm.addView(view, p); true } catch (e: RuntimeException) { Log.w(TAG, "pencere açılamadı", e); false }
    }

    private fun begin(): Boolean {
        val prefs = getSharedPreferences("captionlens", Context.MODE_PRIVATE)
        val console = XboxConsole.parse(prefs.getString("console", null)) ?: return false
        val pack = Pack.open(File(filesDir, "gta6-tr.pack")) ?: return false

        val c = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(0.042).toFloat())
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(0xD9000000.toInt())
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
            setPadding(px(0.022), px(0.008), px(0.022), px(0.010))
            maxWidth = (resources.displayMetrics.widthPixels * 0.8).toInt()
            visibility = View.GONE
        }
        val h = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(0.022).toFloat())
            setTextColor(0xFFB8F5B0.toInt())
            setBackgroundColor(0x99000000.toInt())
            setPadding(px(0.012), px(0.006), px(0.012), px(0.006))
            visibility = View.GONE
        }
        val sv = ScreenView(this)
        if (overlay(sv, Gravity.TOP or Gravity.START, 0, 0, fill = true)) screen = sv
        if (!overlay(c, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, px(0.05))) return false
        caption = c
        if (overlay(h, Gravity.TOP or Gravity.START, px(0.03), px(0.03))) hud = h

        Stats.reset()
        val r = Reader(Lookup(pack), getExternalFilesDir(null)?.let { File(it, "okunan.txt") }, Translator(File(filesDir, "canli-ceviri.tsv")).also { translator = it }) { text -> main.post { showCaption(text) } }
        reader = r
        val s = XboxStreamSource(applicationContext, console, Xbox.chain(this), FRAME_INTERVAL_MS, softwareDecode = true, keyframeIntervalMs = KEYFRAME_MS)
        s.state.onChange = { st -> main.post { if (source === s) onSourceState(st) } }
        source = s
        running = true
        onSourceState(SourceState.Connecting)
        s.start { f -> r.onFrame(f) }
        main.postDelayed(logTick, 10_000)
        return true
    }

    private fun showCaption(text: String?) {
        val c = caption ?: return
        if (text.isNullOrBlank()) c.visibility = View.GONE
        else { c.text = text; c.visibility = View.VISIBLE }
    }

    private val hideHud = Runnable { if (!statsOn) hud?.visibility = View.GONE }

    private fun onSourceState(st: SourceState) {
        stateText = when (st) {
            SourceState.Idle, SourceState.Preparing, SourceState.Connecting -> "Xbox'a bağlanılıyor…"
            SourceState.Streaming -> "Xbox bağlı"
            is SourceState.Reconnecting -> "Xbox'a yeniden bağlanılıyor… (${st.reasonKey})"
            is SourceState.Failed -> "Xbox bağlantısı kurulamadı (${st.reasonKey}${st.detail?.let { ": $it" } ?: ""})"
        }
        Log.i(TAG, "durum: $stateText")
        main.removeCallbacks(hideHud)
        if (!statsOn) {
            // Durum değişince kısa süre gösterilir; bağlantı kurulamadıysa ekranda kalır.
            hud?.text = "CaptionLens: $stateText"
            hud?.visibility = View.VISIBLE
            if (st !is SourceState.Failed) main.postDelayed(hideHud, 4_000)
        }
    }

    /** Tanı: 10 saniyede bir tek satır. */
    private val logTick = object : Runnable {
        private var k = 0L; private var f = 0L; private var o = 0L
        override fun run() {
            val s = source ?: return
            Log.i(TAG, "10sn: anahtar ${s.keys - k} (istek ${s.directRequests}+${s.fallbackRequests}) kare ${Stats.frames - f} okuma ${Stats.ocrRuns - o} ${Stats.lastOcrMs}ms bulundu ${Stats.hits} canlı ${Stats.translated} yok ${Stats.misses}")
            k = s.keys; f = Stats.frames; o = Stats.ocrRuns
            main.postDelayed(this, 10_000)
        }
    }

    /** Tüm ekran çevirisi (telefon, harita, menü): ayarla açılır, varsayılan kapalı. */
    private fun setScreen(on: Boolean) {
        val r = reader ?: return
        if (on) {
            if (r.onScreen == null) r.onScreen = { items -> main.post { if (reader?.onScreen != null) screen?.show(items) } }
        } else {
            r.onScreen = null
            screen?.show(emptyList())
        }
    }

    private fun setStats(on: Boolean) {
        if (on == statsOn) return
        statsOn = on
        main.removeCallbacks(hideHud)
        main.removeCallbacks(statsTick)
        if (on) { hud?.visibility = View.VISIBLE; statsTick.run() } else hud?.visibility = View.GONE
    }

    private val statsTick = object : Runnable {
        private var lastFrames = 0L
        private var lastRuns = 0L
        private var pssKb = 0
        private var n = 0
        override fun run() {
            if (!statsOn) return
            if (n++ % 5 == 0) pssKb = Debug.getPss().toInt()
            val f = Stats.frames; val o = Stats.ocrRuns
            hud?.text = "$stateText\n" +
                "bellek: ${pssKb / 1024} MB\n" +
                "kare: ${f - lastFrames}/sn  ${Stats.frameSize}\n" +
                "okuma: ${o - lastRuns}/sn  ${Stats.lastOcrMs} ms  atlanan ${Stats.skipped}\n" +
                "anahtar kare: ${source?.keys ?: 0}  istek: ${source?.directRequests ?: 0}+${source?.fallbackRequests ?: 0}\n" +
                "paket: ${Stats.hits} bulundu, canlı çeviri ${Stats.translated}, ${Stats.misses} yok\n" +
                "son: ${Stats.lastText}"
            lastFrames = f; lastRuns = o
            main.postDelayed(this, 1_000)
        }
    }

    override fun onDestroy() {
        running = false
        GlassActivity.close()
        stateText = ""
        statsOn = false
        main.removeCallbacksAndMessages(null)
        source?.let { it.state.onChange = null; it.stop() }
        source = null
        reader?.close()
        reader = null
        translator?.close()
        translator = null
        screen?.let { runCatching { wm.removeView(it) } }
        screen = null
        caption?.let { runCatching { wm.removeView(it) } }
        hud?.let { runCatching { wm.removeView(it) } }
        caption = null
        hud = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CaptionLens"
        private const val CHANNEL = "play"
        private const val FRAME_INTERVAL_MS = 150L
        private const val KEYFRAME_MS = 350L

        @Volatile var running = false
            private set
        @Volatile var stateText = ""
            private set
    }
}

/** Tüm ekran çevirilerini yazının kendi yerinin üstüne çizer: koyu kutu, içine sığacak boyutta Türkçe metin. */
private class ScreenView(context: Context) : View(context) {
    private var items: List<ScreenItem> = emptyList()
    private val back = android.graphics.Paint().apply { color = 0xF0101418.toInt() }
    private val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    fun show(list: List<ScreenItem>) {
        if (list.isEmpty() && items.isEmpty()) return
        items = list
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width; val h = height
        val pad = h * 0.004f
        for (it in items) {
            val l = it.left * w; val t = it.top * h
            val bw = (it.right - it.left) * w; val bh = (it.bottom - it.top) * h
            var size = (bh / it.lines.coerceAtLeast(1) * 0.82f).coerceIn(h * 0.014f, h * 0.04f)
            var layout: android.text.StaticLayout
            val boxW = bw.toInt().coerceAtLeast((h * 0.08f).toInt())
            while (true) {
                paint.textSize = size
                layout = android.text.StaticLayout.Builder.obtain(it.text, 0, it.text.length, paint, boxW).build()
                if (layout.height <= bh + pad * 2 || size <= h * 0.014f) break
                size *= 0.92f
            }
            val drawH = maxOf(bh, layout.height.toFloat())
            canvas.drawRect(l - pad, t - pad, l + boxW + pad, t + drawH + pad, back)
            canvas.save()
            canvas.translate(l, t)
            layout.draw(canvas)
            canvas.restore()
        }
    }
}
