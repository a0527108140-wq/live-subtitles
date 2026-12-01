package com.ariel.subtitles

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Captures the audio other apps are playing, cuts it into short clips,
 * sends each clip to Gemini and shows the Hebrew result in the floating bar.
 */
class CaptionService : Service() {

    companion object {
        const val ACTION_STOP = "com.ariel.subtitles.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "captions"
        private const val SAMPLE_RATE = 16_000
        private const val MIN_CHUNK_SECONDS = 4
        private const val SILENCE_RMS = 250.0

        @Volatile
        var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    private var overlay: Overlay? = null
    private val net: ExecutorService = Executors.newSingleThreadExecutor()
    private val pending = AtomicInteger(0)

    @Volatile
    private var active = false
    @Volatile
    private var lastText = ""
    @Volatile
    private var pauseUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY

        // Must be in the foreground before asking for the media projection.
        startInForeground()

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            null
        }
        if (p == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { stopSelf() }
            }
        }, main)

        overlay = Overlay(this) { stopSelf() }.also {
            it.show()
            it.setText("מאזין...")
        }

        try {
            startCapture(p)
        } catch (e: Exception) {
            overlay?.setText("⚠ לא הצלחתי להתחיל הקלטה: ${e.message}")
        }
        running = true
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "כתוביות חיות", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = Intent(this, CaptionService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("כתוביות חיות פועלות")
            .setContentText("לסיום: לחץ על עצור או על ✕ בחלון הכתוביות")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "עצור", stopPi).build())
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    @SuppressLint("MissingPermission")
    private fun startCapture(p: MediaProjection) {
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(minBuf * 4, SAMPLE_RATE * 2))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        recorder = rec
        rec.startRecording()
        active = true

        Thread {
            // Free-tier keys allow only a few requests per minute, so each clip
            // covers 60/RPM seconds. No audio is dropped between clips.
            val rpm = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
                .getInt(Prefs.RPM, Prefs.DEFAULT_RPM).coerceIn(1, 60)
            val chunkSeconds = max(MIN_CHUNK_SECONDS, (60 + rpm - 1) / rpm)
            val chunkBytes = SAMPLE_RATE * 2 * chunkSeconds
            val buf = ByteArray(chunkBytes)
            var silentChunks = 0
            while (active) {
                var off = 0
                while (active && off < chunkBytes) {
                    val n = rec.read(buf, off, chunkBytes - off)
                    if (n < 0) {
                        active = false
                        main.post { overlay?.setText("⚠ ההקלטה נעצרה (קוד $n)") }
                        break
                    }
                    off += n
                }
                if (!active) break

                val pcm = buf.copyOf()
                if (rms(pcm) < SILENCE_RMS) {
                    silentChunks++
                    if (silentChunks >= 2) main.post { overlay?.setText("") }
                    continue
                }
                silentChunks = 0
                if (System.currentTimeMillis() < pauseUntil) continue
                // Don't let requests pile up if the network is slow.
                if (pending.get() >= 2) continue
                pending.incrementAndGet()
                net.execute {
                    try {
                        handleChunk(pcm)
                    } finally {
                        pending.decrementAndGet()
                    }
                }
            }
        }.apply { name = "audio-capture" }.start()
    }

    private fun handleChunk(pcm: ByteArray) {
        val prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        val key = prefs.getString(Prefs.KEY, "")?.trim().orEmpty()
        val model = prefs.getString(Prefs.MODEL, "")?.trim().orEmpty()
            .ifEmpty { Prefs.DEFAULT_MODEL }
        if (key.isEmpty()) {
            main.post { overlay?.setText("⚠ חסר מפתח Gemini באפליקציה") }
            return
        }
        val text = try {
            GeminiClient.transcribe(key, model, Wav.wrap(pcm, SAMPLE_RATE), lastText).trim()
        } catch (e: Exception) {
            val msg = e.message ?: "שגיאת רשת"
            if (msg.startsWith("Gemini 429")) {
                val secs = Regex("retry in ([0-9.]+)s").find(msg)?.groupValues?.get(1)
                    ?.toDoubleOrNull()?.toLong()?.plus(1) ?: 20L
                pauseUntil = System.currentTimeMillis() + secs * 1000
                "⏳ הגעת למגבלת הבקשות של Gemini. ממשיך בעוד $secs שניות"
            } else {
                "⚠ " + msg.take(160)
            }
        }
        if (!active) return
        if (text.isEmpty() || text == "-") return
        if (!text.startsWith("⚠") && !text.startsWith("⏳")) lastText = text
        main.post { overlay?.setText(text) }
    }

    private fun rms(b: ByteArray): Double {
        var sum = 0.0
        var i = 0
        while (i < b.size - 1) {
            val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        return sqrt(sum / (b.size / 2))
    }

    override fun onDestroy() {
        active = false
        running = false
        try { recorder?.stop() } catch (_: Exception) { }
        recorder?.release()
        recorder = null
        try { projection?.stop() } catch (_: Exception) { }
        projection = null
        net.shutdownNow()
        overlay?.hide()
        overlay = null
        super.onDestroy()
    }
}
