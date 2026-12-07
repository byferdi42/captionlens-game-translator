// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Nino contributors
// captionlens: Nino'nun service/FrameSource.kt dosyasından; coroutine akışları yerine küçük bir durum hücresi kullanır.
package com.ninotranslator.mobile.service

import android.content.Context
import java.nio.ByteBuffer

enum class SourceKind { REMOTE_PLAY, CAPTURE_CARD, XBOX, DEBUG_FRAMES }

/** Kaynaktan gelen kare: parlaklık düzlemi. [luma] yalnız dinleyici çağrısı süresince geçerlidir. */
class VideoFrame(
    val luma: ByteBuffer,
    val width: Int,
    val height: Int,
    val stride: Int,
    val timestampMs: Long,
    val chroma: ChromaPlanes? = null,
)

class ChromaPlanes(val u: ByteBuffer, val v: ByteBuffer, val rowStride: Int, val pixelStride: Int)

sealed interface SourceState {
    data object Idle : SourceState
    data object Preparing : SourceState
    data object Connecting : SourceState
    data object Streaming : SourceState
    data class Reconnecting(val reasonKey: String, val detail: String? = null) : SourceState
    data class Failed(val reasonKey: String, val detail: String? = null) : SourceState
}

/** Değeri değişince [onChange]'i çağıran hücre (çağrı, değeri değiştiren iş parçacığında gelir). */
class StateCell<T>(initial: T) {
    @Volatile var onChange: ((T) -> Unit)? = null
    @Volatile var value: T = initial
        set(v) { field = v; onChange?.invoke(v) }
}

interface FrameSource {
    val kind: SourceKind
    val state: StateCell<SourceState>
    fun start(sink: (VideoFrame) -> Unit)
    fun stop()
    fun frameCount(): Long
}

data class TextRef(val key: String, val arg: String? = null)

/** CaptionLens'te metin kaynağı yok: anahtarın kendisi döner. */
class ServiceStrings(@Suppress("UNUSED_PARAMETER") context: Context) {
    fun get(ref: TextRef): String = ref.key
}
