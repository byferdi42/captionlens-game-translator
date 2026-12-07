// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager

/**
 * TV'nin HDMI ekranının üstünde duran tamamen saydam, boş pencere. Tek işi uygulamayı "öndeki uygulama" yapmak:
 * Android arka plandaki uygulamaya daha az çekirdek verir ve yazı okuma ~1 saniyeye çıkar; öndeyken ~0,1 saniyedir.
 * Altyazıyı bu pencere değil PlayService çizer; pencere başka bir ekranın arkasında kalırsa altyazı (yavaş da olsa) sürer.
 */
class GlassActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PlayService.running) { finish(); return }
        window.setDimAmount(0f)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        current = this
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var current: GlassActivity? = null

        fun open(context: Context) {
            context.startActivity(Intent(context, GlassActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }

        fun close() { current?.finish() }
    }
}
