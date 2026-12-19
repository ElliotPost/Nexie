package dev.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Records one spoken request. Runs as a short-lived foreground service (type "microphone"),
 * because Android only lets apps use the mic while they're in the foreground.
 * Stops by itself after you finish speaking (silence detection).
 */
class VoiceService : Service() {

    companion object {
        @Volatile private var pending: CompletableDeferred<ByteArray?>? = null
        @Volatile private var cancelled = false

        suspend fun record(ctx: Context): ByteArray? {
            val d = CompletableDeferred<ByteArray?>()
            pending = d; cancelled = false
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceService::class.java))
                return d.await()
            } finally {
                pending = null
                ctx.stopService(Intent(ctx, VoiceService::class.java))
            }
        }

        fun cancel() { cancelled = true }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started) return START_NOT_STICKY
        started = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("nexie_voice", "Nexie voice", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "nexie_voice")
            .setContentTitle("Nexie is listening")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(42, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(42, n)
        } catch (e: Exception) {
            pending?.complete(null); stopSelf(); return START_NOT_STICKY
        }
        scope.launch { pending?.complete(capture()) }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()

    private suspend fun capture(): ByteArray? {
        val file = File(cacheDir, "nexie_voice.aac")
        val r = newRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16000)
            r.setAudioEncodingBitRate(48000)
            r.setOutputFile(file.absolutePath)
            r.prepare(); r.start()
            r.maxAmplitude // first read resets the meter
            var t = 0; var quiet = 0; var speech = false
            while (t < 30_000 && !cancelled) {
                delay(100); t += 100
                if (r.maxAmplitude > 2000) { speech = true; quiet = 0 } else quiet += 100
                if (speech && quiet >= 1500) break   // finished talking
                if (!speech && t >= 8000) break      // never started
            }
            runCatching { r.stop() }
            if (!speech || cancelled) return null
            return file.readBytes()
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { r.release() }
            file.delete()
        }
    }
}

/** Text-to-speech wrapper. Uses whatever TTS engine the phone has (Huawei, Google, ...). */
class Speaker(ctx: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(ctx.applicationContext, this)
    @Volatile var ready = false; private set

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        var r = tts.setLanguage(Locale.getDefault())
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) r = tts.setLanguage(Locale.US)
        ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
    }

    fun speak(text: String) {
        if (!ready) return
        val clean = text.replace(Regex("[\\p{So}\\p{Cs}*_`#]"), "").trim()
        if (clean.isNotEmpty()) tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "nexie")
    }

    fun stop() { if (ready) tts.stop() }
    fun shutdown() { tts.stop(); tts.shutdown() }
}
