// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Nino contributors
// captionlens: Nino'nun xbox/XboxAccount.kt dosyasından yalnız hata türleri kaldı; giriş akışı com.captionlens.tv içinde.
package com.ninotranslator.mobile.xbox

/** Xbox hata türleri. */
enum class XboxErrorKind { SIGN_IN, EXPIRED, NO_ACCOUNT, OFFLINE, UNEXPECTED, NOT_READY }

class XboxException(val kind: XboxErrorKind, val detail: String? = null) : Exception(detail ?: kind.name)
