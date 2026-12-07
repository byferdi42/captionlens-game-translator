// SPDX-License-Identifier: AGPL-3.0-only
// captionlens: Nino'nun Xbox kodunun beklediği ayar türlerinin küçültülmüş karşılıkları.
// XboxConsole ve XboxQuality, Nino'nun data/SettingTypes.kt dosyasından alınmıştır (Copyright (C) 2026 Nino contributors).
package com.ninotranslator.mobile.data

import com.ninotranslator.core.json.Json
import com.ninotranslator.core.json.bool
import com.ninotranslator.core.json.str

enum class XboxQuality { P1080, P720 }

/** Seçilen Xbox. */
data class XboxConsole(
    val id: String,
    val name: String? = null,
    val model: String? = null,
    val streamingEnabled: Boolean = false,
    val powerState: String? = null,
) {
    fun toJson(): String = Json.write(linkedMapOf<String, Any?>("id" to id).apply {
        if (name != null) put("name", name)
        if (model != null) put("model", model)
        put("streamingEnabled", streamingEnabled)
        if (powerState != null) put("powerState", powerState)
    })

    companion object {
        fun parse(json: String?): XboxConsole? {
            val m = json?.let { runCatching { Json.parseObject(it) }.getOrNull() } ?: return null
            val id = m.str("id")?.takeIf { it.isNotBlank() } ?: return null
            return XboxConsole(id, m.str("name"), m.str("model"), m.bool("streamingEnabled") ?: false, m.str("powerState"))
        }
    }
}

/** captionlens sabit ayarları: bellek için 720p, oyun sesi TV'de ikinci kez çalınmaz. */
object NinoSettings {
    val xboxQuality = XboxQuality.P720
    val xboxAudioOnDevice = false
}

object Nino {
    val settings = NinoSettings
}
