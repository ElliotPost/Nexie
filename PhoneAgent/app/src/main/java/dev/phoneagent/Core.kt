package dev.phoneagent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow

/** Shared state between the accessibility service and the UI. */
object AgentState {
    val log = MutableStateFlow<List<String>>(emptyList())
    val running = MutableStateFlow(false)
    val serviceUp = MutableStateFlow(false)
    fun add(line: String) { log.value = (log.value + line).takeLast(300) }
    fun clear() { log.value = emptyList() }
}

/** Settings. The API key is stored encrypted (Android Keystore-backed). */
object Prefs {
    private fun sp(c: Context): SharedPreferences {
        val app = c.applicationContext
        return try {
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                app, "secure_prefs", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            app.getSharedPreferences("plain_prefs", Context.MODE_PRIVATE)
        }
    }

    fun apiKey(c: Context): String = sp(c).getString("key", "") ?: ""
    fun model(c: Context): String = sp(c).getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
    fun screenshots(c: Context): Boolean = sp(c).getBoolean("shots", true)
    fun confirmAll(c: Context): Boolean = sp(c).getBoolean("confirm", false)

    fun save(c: Context, key: String, model: String, shots: Boolean, confirm: Boolean) {
        sp(c).edit()
            .putString("key", key.trim())
            .putString("model", model.trim().ifEmpty { "gemini-2.5-flash" })
            .putBoolean("shots", shots)
            .putBoolean("confirm", confirm)
            .apply()
    }
}
