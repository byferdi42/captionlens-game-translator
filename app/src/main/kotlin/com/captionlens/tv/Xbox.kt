// SPDX-License-Identifier: AGPL-3.0-only
package com.captionlens.tv

import android.content.Context
import com.ninotranslator.core.http.UrlConnectionTransport
import com.ninotranslator.core.json.Json
import com.ninotranslator.core.json.str
import com.ninotranslator.mobile.xbox.XboxTokenChain
import com.ninotranslator.mobile.xbox.XboxTokenStore
import java.io.File
import java.time.Instant

/** Microsoft jetonu uygulamanın özel klasöründe tek dosyada durur. */
class FileTokenStore(private val file: File) : XboxTokenStore {
    @Synchronized
    override fun load(): Map<String, Any?>? =
        if (file.isFile) runCatching { Json.parseObject(file.readText()) }.getOrNull() else null

    /** Yanıtta `refresh_token` yoksa öncekini korur; `expires_in` saniyesini `expires_on` anına çevirir. */
    @Synchronized
    override fun save(response: Map<String, Any?>, nowMs: Long) {
        val m = LinkedHashMap(response)
        if ((m["refresh_token"] as? String).isNullOrBlank()) {
            val old = load()?.str("refresh_token")
            if (!old.isNullOrBlank()) m["refresh_token"] = old
        }
        (m["expires_in"] as? Number)?.let { m["expires_on"] = Instant.ofEpochMilli(nowMs + it.toLong() * 1000).toString() }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(Json.write(m))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    @Synchronized
    override fun clear() { file.delete() }
}

object Xbox {
    @Volatile private var chain: XboxTokenChain? = null

    fun tokenFile(context: Context) = File(context.applicationContext.filesDir, "xbox-token.json")

    fun chain(context: Context): XboxTokenChain = chain ?: synchronized(this) {
        chain ?: XboxTokenChain(UrlConnectionTransport, FileTokenStore(tokenFile(context))).also { chain = it }
    }

    fun signOut(context: Context) {
        chain?.reset()
        tokenFile(context).delete()
    }
}
