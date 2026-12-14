package com.hftv.tv.data

import android.content.Context
import androidx.core.content.edit
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID

data class Session(val server: String, val userId: String, val token: String, val userName: String) {
    val host: String = server.toHttpUrl().host
}

/** Keeps the Emby session token in the app's private storage. The password is never stored. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString("device_id", null)
        ?: ("hftv-tv-" + UUID.randomUUID().toString().take(12)).also { id -> prefs.edit { putString("device_id", id) } }

    @Volatile
    var current: Session? = load()
        private set

    private fun load(): Session? {
        val server = prefs.getString("server", null) ?: return null
        val userId = prefs.getString("user_id", null) ?: return null
        val token = prefs.getString("token", null) ?: return null
        return runCatching { Session(server, userId, token, prefs.getString("user_name", "") ?: "") }.getOrNull()
    }

    fun save(s: Session) {
        prefs.edit {
            putString("server", s.server)
            putString("user_id", s.userId)
            putString("token", s.token)
            putString("user_name", s.userName)
        }
        current = s
    }

    fun clear() {
        prefs.edit { remove("server"); remove("user_id"); remove("token"); remove("user_name") }
        current = null
    }
}
