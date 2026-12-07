// SPDX-License-Identifier: AGPL-3.0-only
// captionlens: telemetri yok; yakalanan hata yalnız günlüğe yazılır.
package com.ninotranslator.mobile.telemetry

import android.util.Log

object CrashLog {
    fun noteHandled(what: String, error: Throwable) { Log.w("CaptionLens", what, error) }
}
