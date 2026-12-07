// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Nino contributors
package com.ninotranslator.mobile.xbox

import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder

/**
 * Çözücüden çıkan Java istisnası uygulamayı kapatmasın diye sarmalayıcı. libwebrtc, DecodingQueue'dan çağırdığı
 * Java çözücüsü istisna fırlatınca bilinçli olarak abort eder (jvm.cc, CHECK_EXCEPTION; 4.5.4 bildirimlerindeki
 * SIGABRT). Burada istisna yakalanır, [report] ile kaydedilir, çözücü bırakılır ve bir kez [fallback] (Android'in
 * kendi yazılım çözücüsü) kurulur; çağrıya ERROR dönülür (libwebrtc anahtar kare ister). Yedek de bozulursa çözme
 * durur ama uygulama açık kalır. Tüm çağrılar libwebrtc'nin çözme iş parçacığından gelir.
 */
class GuardedDecoder(
    primary: VideoDecoder,
    private val fallback: () -> VideoDecoder?,
    private val report: (step: String, error: Throwable) -> Unit,
) : VideoDecoder {
    private var active: VideoDecoder? = primary
    private var usedFallback = false
    private var settings: VideoDecoder.Settings? = null
    private var callback: VideoDecoder.Callback? = null

    /** Yakalanan istisna sayısı (deneme ve günlük için). */
    var failures = 0
        private set

    /** Yedek çözücüye geçildi mi. */
    val onFallback: Boolean get() = usedFallback && active != null

    // Parametreler null olabilir: libwebrtc decode'a DecodeInfo olarak hep null verir (video_decoder_wrapper.cc). Kotlin'in
    // null denetimi gövdeden önce NPE fırlatır ve libwebrtc abort eder: 4.5.0–4.5.4'teki Xbox çöküşünün asıl sebebi.
    override fun initDecode(settings: VideoDecoder.Settings?, callback: VideoDecoder.Callback?): VideoCodecStatus {
        if (settings == null || callback == null) return VideoCodecStatus.ERR_PARAMETER
        this.settings = settings
        this.callback = callback
        return guarded("initDecode") { it.initDecode(settings, callback) }
    }

    override fun decode(image: EncodedImage?, info: VideoDecoder.DecodeInfo?): VideoCodecStatus {
        if (image == null) return VideoCodecStatus.ERR_PARAMETER
        return guarded("decode") { it.decode(image, info) }
    }

    override fun release(): VideoCodecStatus {
        val d = active ?: return VideoCodecStatus.OK
        return try { d.release() } catch (t: Throwable) { failures++; report("release", t); VideoCodecStatus.OK }
    }

    override fun getImplementationName(): String =
        runCatching { active?.implementationName }.getOrNull() ?: "Nino (çözücü durdu)"

    private inline fun guarded(step: String, call: (VideoDecoder) -> VideoCodecStatus): VideoCodecStatus {
        val d = active ?: return VideoCodecStatus.ERROR
        return try {
            call(d)
        } catch (t: Throwable) {
            failures++
            runCatching { report(if (usedFallback) "$step (yedek)" else step, t) }
            replace()
            VideoCodecStatus.ERROR
        }
    }

    /** Bozulan çözücüyü bırakır; ilk kez ise yedeği aynı ayarlarla kurar. */
    private fun replace() {
        runCatching { active?.release() }
        active = null
        if (usedFallback) return
        usedFallback = true
        val next = try { fallback() } catch (t: Throwable) { runCatching { report("yedek oluşturma", t) }; null } ?: return
        val s = settings
        val cb = callback
        if (s != null && cb != null) {
            val status = try { next.initDecode(s, cb) } catch (t: Throwable) {
                failures++
                runCatching { report("initDecode (yedek)", t) }
                null
            }
            if (status != VideoCodecStatus.OK) { runCatching { next.release() }; return }
        }
        active = next
    }
}
