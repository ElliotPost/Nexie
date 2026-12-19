package dev.phoneagent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow

const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

/** Shared state between the accessibility service, the overlay and the app UI. */
object AgentState {
    val log = MutableStateFlow<List<String>>(emptyList())
    val running = MutableStateFlow(false)
    val serviceUp = MutableStateFlow(false)
    val status = MutableStateFlow("")
    fun add(line: String) { log.value = (log.value + line).takeLast(300) }
    fun clear() { log.value = emptyList() }
}

/** Settings. The API key is stored encrypted (Android Keystore-backed). */
object Prefs {
    @Volatile private var cached: SharedPreferences? = null

    private fun sp(c: Context): SharedPreferences {
        cached?.let { return it }
        val app = c.applicationContext
        val created = try {
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                app, "secure_prefs", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            app.getSharedPreferences("plain_prefs", Context.MODE_PRIVATE)
        }
        cached = created
        return created
    }

    fun apiKey(c: Context): String = sp(c).getString("key", "") ?: ""
    // "model_v3" on purpose: ignores older saved model names so the new default applies
    fun model(c: Context): String = sp(c).getString("model_v3", DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
    fun screenshots(c: Context): Boolean = sp(c).getBoolean("shots", true)
    fun confirmAll(c: Context): Boolean = sp(c).getBoolean("confirm", false)
    fun speakAll(c: Context): Boolean = sp(c).getBoolean("speak", false)
    /** 0 = off (no acting out tasks), 1 = normal, 2 = fast */
    fun animSpeed(c: Context): Int = sp(c).getInt("anim", 2)
    fun roam(c: Context): Boolean = sp(c).getBoolean("roam", true)

    fun save(c: Context, key: String, model: String, shots: Boolean, confirm: Boolean, speak: Boolean, anim: Int, roam: Boolean) {
        sp(c).edit()
            .putString("key", key.trim())
            .putString("model_v3", model.trim().ifEmpty { DEFAULT_MODEL })
            .putBoolean("shots", shots)
            .putBoolean("confirm", confirm)
            .putBoolean("speak", speak)
            .putInt("anim", anim)
            .putBoolean("roam", roam)
            .apply()
    }
}
