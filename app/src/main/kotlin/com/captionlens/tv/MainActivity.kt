// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.media.tv.TvContract
import android.net.Uri
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ninotranslator.mobile.data.XboxConsole
import com.ninotranslator.mobile.xbox.DevicePoll
import com.ninotranslator.mobile.xbox.XboxErrorKind
import com.ninotranslator.mobile.xbox.XboxException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Tek ekran. Kurulum sırayla ilerler: Microsoft girişi, Xbox seçimi, paket, HDMI girişi. Oyun ekranında HDMI görüntüsü
 * uygulamanın içinde (TvView) gösterilir, Türkçe altyazı üstüne yazılır; Xbox yayını yalnız okumak için arka planda izlenir.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "cl-io").apply { isDaemon = true } }
    private lateinit var prefs: SharedPreferences

    private lateinit var menu: LinearLayout
    private lateinit var status: TextView
    private lateinit var code: TextView
    private lateinit var buttons: LinearLayout

    /** Ana menü ekranda mı: geri dönünce durum yenilenir. */
    private var atReady = false
    /** Süren giriş/indirme işlerini geçersiz kılmak için. */
    @Volatile private var epoch = 0

    private val packFile: File get() = File(filesDir, "gta6-tr.pack")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("captionlens", Context.MODE_PRIVATE)
        buildViews()
        advance()
        intent?.getStringExtra("test")?.let { TestRun.start(this, File(it)) }
    }

    // ---- görünüm ----

    private fun px(fraction: Double) = (resources.displayMetrics.heightPixels * fraction).toInt()

    private fun text(sizeFraction: Double, color: Int = Color.WHITE) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(sizeFraction).toFloat())
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun buildViews() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(0.1), px(0.06), px(0.1), px(0.06))
        }
        menu.addView(text(0.07).apply { text = "CaptionLens"; typeface = Typeface.DEFAULT_BOLD })
        status = text(0.032, 0xFFD0D6E0.toInt()).apply { setPadding(0, px(0.03), 0, px(0.02)) }
        menu.addView(status)
        code = text(0.11, 0xFF7CC4FF.toInt()).apply { typeface = Typeface.MONOSPACE; letterSpacing = 0.15f; visibility = View.GONE }
        menu.addView(code)
        buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, px(0.03), 0, 0) }
        menu.addView(buttons)

        root.addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
    }

    private fun show(message: String, bigCode: String? = null) {
        status.text = message
        code.text = bigCode.orEmpty()
        code.visibility = if (bigCode == null) View.GONE else View.VISIBLE
        buttons.removeAllViews()
    }

    private fun button(label: String, focus: Boolean = false, action: () -> Unit) {
        val b = Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(0.032).toFloat())
            setTextColor(Color.WHITE)
            setBackgroundColor(IDLE)
            setPadding(px(0.05), px(0.016), px(0.05), px(0.016))
            isFocusable = true
            setOnFocusChangeListener { v, has -> v.setBackgroundColor(if (has) FOCUSED else IDLE) }
            setOnClickListener { action() }
        }
        buttons.addView(b, LinearLayout.LayoutParams(px(0.75), WRAP_CONTENT).apply { topMargin = px(0.014) })
        if (focus) b.requestFocus()
    }

    // ---- kurulum adımları ----

    private fun advance() {
        if (isFinishing) return
        atReady = false
        when {
            !Xbox.tokenFile(this).isFile -> signIn()
            console() == null -> pickConsole()
            !packFile.isFile -> fetchPack()
            hdmiId() == null -> pickHdmi()
            else -> ready()
        }
    }

    private fun console(): XboxConsole? = XboxConsole.parse(prefs.getString("console", null))
    private fun hdmiId(): String? = prefs.getString("hdmi", null)?.takeIf { id -> hdmiPorts().any { it.id == id } }

    private fun failed(message: String) {
        show(message)
        button("Tekrar dene", focus = true) { advance() }
    }

    private fun signIn() {
        val my = ++epoch
        val chain = Xbox.chain(this)
        show("Microsoft'tan giriş kodu alınıyor…")
        Thread({
            try {
                val grant = chain.requestDeviceCode()
                main.post {
                    if (my == epoch) show("Telefon ya da bilgisayarda microsoft.com/link adresini açın,\nXbox'taki Microsoft hesabıyla girip bu kodu yazın:", grant.userCode)
                }
                val deadline = System.currentTimeMillis() + grant.expiresInSec * 1000
                var interval = grant.intervalSec.coerceAtLeast(2) * 1000
                while (my == epoch) {
                    Thread.sleep(interval)
                    if (my != epoch) return@Thread
                    if (System.currentTimeMillis() >= deadline) throw XboxException(XboxErrorKind.EXPIRED)
                    val r = try { chain.pollDeviceCode(grant.deviceCode) } catch (e: IOException) { continue }
                    when (r) {
                        DevicePoll.Pending, DevicePoll.ServerBusy -> Unit
                        DevicePoll.SlowDown -> interval += 5_000
                        DevicePoll.Expired -> throw XboxException(XboxErrorKind.EXPIRED)
                        DevicePoll.Declined -> throw XboxException(XboxErrorKind.SIGN_IN)
                        is DevicePoll.Failed -> throw XboxException(XboxErrorKind.UNEXPECTED, r.detail)
                        is DevicePoll.Done -> {
                            chain.signedIn(r.response)
                            main.post { if (my == epoch) advance() }
                            return@Thread
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "giriş", e)
                val why = when ((e as? XboxException)?.kind) {
                    XboxErrorKind.EXPIRED -> "Kodun süresi doldu."
                    XboxErrorKind.SIGN_IN -> "Giriş reddedildi."
                    XboxErrorKind.OFFLINE -> "İnternet bağlantısı yok."
                    else -> "Giriş yapılamadı: ${e.message}"
                }
                main.post { if (my == epoch) failed(why) }
            }
        }, "cl-signin").apply { isDaemon = true }.start()
    }

    private fun pickConsole() {
        val my = ++epoch
        show("Hesaptaki Xbox'lar aranıyor…")
        io.execute {
            try {
                val list = Xbox.chain(this).consoles()
                main.post {
                    if (my != epoch) return@post
                    when {
                        list.isEmpty() -> failed("Bu hesapta Xbox bulunamadı.")
                        list.size == 1 -> { saveConsole(list[0]); advance() }
                        else -> {
                            show("Hangi Xbox?")
                            list.forEachIndexed { i, c ->
                                button((c.name ?: c.id) + if (c.streamingEnabled) "" else "  (uzak özellikler kapalı)", focus = i == 0) { saveConsole(c); advance() }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "xbox listesi", e)
                main.post {
                    if (my != epoch) return@post
                    if ((e as? XboxException)?.kind == XboxErrorKind.SIGN_IN) { Xbox.signOut(this); advance() }
                    else failed("Xbox listesi alınamadı: ${e.message}")
                }
            }
        }
    }

    private fun saveConsole(c: XboxConsole) { prefs.edit().putString("console", c.toJson()).apply() }

    private fun fetchPack() {
        val my = ++epoch
        show("GTA 6 Türkçe paketi indiriliyor…")
        io.execute {
            val gz = File(cacheDir, "pack.json.gz")
            try {
                val c = URL(PACK_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "captionlens")
                try {
                    if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                    c.inputStream.use { input -> gz.outputStream().use { input.copyTo(it, 65_536) } }
                } finally {
                    c.disconnect()
                }
                main.post { if (my == epoch) show("Paket hazırlanıyor…") }
                val n = gz.inputStream().use { Pack.build(it, packFile) }
                prefs.edit().putInt("packLines", n).apply()
                main.post { if (my == epoch) advance() }
            } catch (e: Exception) {
                Log.w(TAG, "paket", e)
                main.post { if (my == epoch) failed("Paket indirilemedi: ${e.message}") }
            } finally {
                gz.delete()
            }
        }
    }

    private class Port(val number: Int, val id: String, val plugged: Boolean)

    private fun hdmiPorts(): List<Port> {
        val manager = getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager ?: return emptyList()
        val list = try { manager.tvInputList } catch (e: RuntimeException) { return emptyList() }
        return list.filter { it.type == TvInputInfo.TYPE_HDMI && it.isPassthroughInput && it.parentId == null }
            .sortedWith(compareBy({ trailingNumber(it.id) }, { it.id }))
            .mapIndexed { i, info ->
                val state = try { manager.getInputState(info.id) } catch (e: RuntimeException) { TvInputManager.INPUT_STATE_CONNECTED_STANDBY }
                Port(i + 1, info.id, state == TvInputManager.INPUT_STATE_CONNECTED)
            }
    }

    private fun trailingNumber(id: String): Long = Regex("(\\d{1,18})\\D*$").find(id)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE

    private fun pickHdmi() {
        ++epoch
        val ports = hdmiPorts()
        if (ports.isEmpty()) { failed("Bu TV'de uygulamanın açabileceği HDMI girişi bulunamadı."); return }
        show("Xbox hangi HDMI girişinde?")
        val first = ports.indexOfFirst { it.plugged }.coerceAtLeast(0)
        ports.forEachIndexed { i, p ->
            button("HDMI ${p.number}" + if (p.plugged) "  (bağlı)" else "", focus = i == first) {
                prefs.edit().putString("hdmi", p.id).putInt("hdmiNo", p.number).apply()
                advance()
            }
        }
    }

    private fun ready() {
        ++epoch
        atReady = true
        val c = console()
        val info = "Xbox: ${c?.name ?: c?.id}   ·   HDMI ${prefs.getInt("hdmiNo", 0)}   ·   GTA 6 paketi: ${prefs.getInt("packLines", 0)} satır"
        if (PlayService.running) {
            show("$info\n\nÇalışıyor: ${PlayService.stateText}\nAltyazı, TV'nin HDMI ekranında oyunun üstünde gösterilir.")
            button("Oyuna dön", focus = true) { openHdmi() }
            button("Durdur") {
                stopService(Intent(this, PlayService::class.java))
                main.postDelayed({ if (atReady) ready() }, 400)
            }
            screenButton { startService(Intent(this, PlayService::class.java)) }
            button(if (prefs.getBoolean("hud", false)) "Tanı bilgisini gizle" else "Tanı bilgisini göster") {
                prefs.edit().putBoolean("hud", !prefs.getBoolean("hud", false)).apply()
                startService(Intent(this, PlayService::class.java))
                ready()
            }
            return
        }
        show(info)
        button("Başlat", focus = true) { startPlay() }
        screenButton { }
        button("HDMI girişini değiştir") { prefs.edit().remove("hdmi").apply(); advance() }
        button("Xbox'ı değiştir") { prefs.edit().remove("console").apply(); advance() }
        button("Microsoft oturumunu kapat") { Xbox.signOut(this); prefs.edit().remove("console").apply(); advance() }
    }

    /** Tüm ekran çevirisi ayarı: telefon, harita ve menü yazılarını yerinde çevirir. Varsayılan kapalı. */
    private fun screenButton(changed: () -> Unit) {
        val on = prefs.getBoolean("screen", false)
        button("Tüm ekran çevirisi (telefon, harita, menü): " + if (on) "AÇIK" else "KAPALI") {
            prefs.edit().putBoolean("screen", !on).apply()
            changed()
            ready()
        }
    }

    // ---- çalıştırma ----

    private fun startPlay() {
        if (!Settings.canDrawOverlays(this)) return askOverlay()
        startForegroundService(Intent(this, PlayService::class.java))
        openHdmi()
    }

    /** Altyazı TV'nin HDMI ekranının üstüne çizilir; bunun için "diğer uygulamaların üzerinde göster" izni gerekir. */
    private fun askOverlay() {
        ++epoch
        atReady = false
        show("Altyazıyı oyunun üstünde gösterebilmek için\n\"diğer uygulamaların üzerinde göster\" izni gerekli.")
        button("İzin ekranını aç", focus = true) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                show("Bu TV'de izin ekranı yok. Bilgisayardan şu komutla verilebilir:\nadb shell appops set $packageName SYSTEM_ALERT_WINDOW allow")
                button("Tekrar dene", focus = true) { advance() }
            }
        }
        button("Geri") { advance() }
    }

    /** TV'nin kendi HDMI ekranına geçer; uygulama arka planda çalışmayı sürdürür. */
    private fun openHdmi() {
        val id = hdmiId() ?: return advance()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // HDMI ekranı açıldıktan sonra üstüne saydam pencere konur (bkz. GlassActivity).
            val app = applicationContext
            main.postDelayed({ if (PlayService.running) runCatching { GlassActivity.open(app) } }, 2_500)
        } catch (e: Exception) {
            Log.w(TAG, "HDMI ekranı açılamadı", e)
            show("HDMI ${prefs.getInt("hdmiNo", 0)} ekranı açılamadı. Kumandadan girişi HDMI ${prefs.getInt("hdmiNo", 0)} yapın; altyazı orada görünür.")
            button("Tamam", focus = true) { advance() }
        }
    }

    override fun onResume() {
        super.onResume()
        if (atReady) ready()
    }

    override fun onDestroy() {
        ++epoch
        io.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "CaptionLens"
        const val PACK_URL = "https://nino-pool.y-demirbag2506.workers.dev/v1/packs/pool-grand-theft-auto-vi?lang=tr"
        const val IDLE = 0xFF1C2433.toInt()
        const val FOCUSED = 0xFF2A7DE1.toInt()
    }
}
