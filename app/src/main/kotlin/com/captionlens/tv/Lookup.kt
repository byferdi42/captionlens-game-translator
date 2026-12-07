// SPDX-License-Identifier: AGPL-3.0-only
// Arama sırası ve tek-düzeltme adımı, Nino'nun LegacyPackLibrary ve FuzzyMatcher mantığını izler
// (Copyright (C) 2026 Nino contributors); paketle aynı anahtarlara ulaşmak için aynı sırayla denenir.
package com.captionlens.tv

import com.ninotranslator.core.packs.PackKey
import com.ninotranslator.core.translation.LineText

/** Okunan altyazı metnini pakette arar: önce tam, sonra tek OCR düzeltmesiyle. */
class Lookup(private val pack: Pack) {

    fun find(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return round(t, false) ?: round(t, true)
    }

    private fun round(text: String, fuzzy: Boolean): String? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val flat = lines.joinToString(" ")
        whole(flat, fuzzy)?.let { return it }
        if (lines.size > 1) {
            val out = ArrayList<String>()
            var ok = true
            for (l in lines) {
                val t = whole(l, fuzzy) ?: bySentence(l, fuzzy)
                if (t != null) out += t else if (!LineText.isCornerText(l)) { ok = false; break }
            }
            if (ok && out.isNotEmpty()) return out.joinToString("\n")
        }
        return bySentence(flat, fuzzy)
    }

    /** Satırın tamamı: etiketsiz gövde, tamamı, bozuk etiketsiz gövde. */
    private fun whole(text: String, fuzzy: Boolean): String? {
        val prefix = LineText.prefix(text)
        if (prefix != null) piece(prefix.body, fuzzy)?.let { return prefix.prefix + it }
        piece(text, fuzzy)?.let { return it }
        val loose = LineText.looseLabel(text)
        if (loose != null && loose.body.isNotBlank()) piece(loose.body, fuzzy)?.let { return it }
        return null
    }

    private fun bySentence(text: String, fuzzy: Boolean): String? {
        val prefix = LineText.prefix(text)
        val parts = LineText.sentences(prefix?.body ?: text)
        if (parts.size < 2) return null
        val out = ArrayList<String>()
        for (p in parts) out += piece(p, fuzzy) ?: return null
        val t = out.joinToString(" ")
        return if (prefix != null) prefix.prefix + t else t
    }

    private fun piece(text: String, fuzzy: Boolean): String? {
        val canon = PackKey.canonical(text)
        if (canon.isEmpty()) return null
        pack.get(PackKey.longOfCanonical(canon))?.let { return it }
        return if (fuzzy) singleCorrection(canon) else null
    }

    /** Tek OCR hatasıyla olabilecek hâller; bulunanların hepsi aynı çeviriye çıkmalı. */
    private fun singleCorrection(canon: String): String? {
        val n = canon.codePointCount(0, canon.length)
        if (n < 6 || n > 48) return null
        val variants = LinkedHashSet<String>()
        for ((from, to) in PAIRS) {
            var at = canon.indexOf(from)
            while (at >= 0) {
                variants += canon.substring(0, at) + to + canon.substring(at + from.length)
                at = canon.indexOf(from, at + 1)
            }
        }
        for (i in canon.indices) {
            if (canon[i] == ' ') {
                variants += canon.substring(0, i) + canon.substring(i + 1)
            } else {
                variants += (canon.substring(0, i) + canon.substring(i + 1)).replace("  ", " ").trim()
                if (i > 0 && canon[i - 1] != ' ') variants += canon.substring(0, i) + " " + canon.substring(i)
            }
        }
        variants.remove(canon)
        var found: String? = null
        for (v in variants) {
            if (v.isEmpty()) continue
            val t = pack.get(PackKey.longOfCanonical(v)) ?: continue
            if (found == null) found = t else if (found != t) return null
        }
        return found
    }

    private companion object {
        val PAIRS = listOf(
            "rn" to "m", "m" to "rn", "cl" to "d", "d" to "cl", "vv" to "w", "ri" to "n", "n" to "ri", "li" to "h",
            "l" to "i", "i" to "l", "1" to "l", "1" to "i", "0" to "o", "5" to "s", "j" to "i", "c" to "e", "e" to "c",
            "a" to "o", "o" to "a", "h" to "b", "b" to "h", "f" to "t", "t" to "f", "u" to "v", "v" to "u", "y" to "v", "q" to "g",
        )
    }
}
