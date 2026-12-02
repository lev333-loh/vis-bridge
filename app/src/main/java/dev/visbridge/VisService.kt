package dev.visbridge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.audiofx.Visualizer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class VisService : Service() {

    enum class Mode { NONE, VISUALIZER, CAPTURE }

    data class Snapshot(
        val running: Boolean = false,
        val mode: Mode = Mode.NONE,
        val clients: Int = 0,
        val bands: FloatArray = FloatArray(24),
        val error: String? = null,
        val themeVersion: Int = 0
    )

    companion object {
        const val PREFS_NAME = "visbridge_prefs"
        const val KEY_MODE = "capture_mode"
        const val KEY_OMARCHY_THEME = "omarchy_theme_json"
        const val KEY_THEME_SOURCE = "theme_source"

        const val ACTION_START_VISUALIZER = "dev.visbridge.START_VISUALIZER"
        const val ACTION_START_CAPTURE = "dev.visbridge.START_CAPTURE"
        const val ACTION_STOP = "dev.visbridge.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "vis_bridge_channel"
        private const val NOTIF_ID = 101
        private const val WS_PORT = 18765

        private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

        @Volatile
        var current = Snapshot()
            private set

        fun addListener(listener: (Snapshot) -> Unit) {
            listeners.add(listener)
            listener(current)
        }

        fun removeListener(listener: (Snapshot) -> Unit) {
            listeners.remove(listener)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val processor = SpectrumProcessor(24)
    private lateinit var wsServer: LocalWsServer

    private var visualizer: Visualizer? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val captureRunning = AtomicBoolean(false)
    private var activeMode = Mode.NONE
    private var lastPushMs = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        wsServer = LocalWsServer(
            port = WS_PORT,
            onClientsChanged = { count ->
                updateSnapshot { it.copy(clients = count) }
            },
            onMessage = { msg ->
                handleClientMessage(msg)
            }
        )
        wsServer.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllCapture()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_CAPTURE -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (code == Activity.RESULT_OK && data != null) {
                    startCaptureMode(code, data)
                } else {
                    updateSnapshot { it.copy(running = false, mode = Mode.NONE, error = getString(R.string.err_capture_cancel)) }
                    stopSelf()
                }
            }
            ACTION_START_VISUALIZER -> {
                startVisualizerMode()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopAllCapture()
        wsServer.stop()
        updateSnapshot { Snapshot(themeVersion = it.themeVersion) }
        requestTileUpdate()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleClientMessage(msg: String) {
        try {
            val obj = JSONObject(msg)
            if (obj.optString("type") == "theme") {
                val theme = obj.optJSONObject("theme") ?: return
                if (theme.optString("bg").isNotEmpty() && theme.optString("accent").isNotEmpty()) {
                    val json = theme.toString()
                    val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    if (prefs.getString(KEY_OMARCHY_THEME, null) != json) {
                        prefs.edit().putString(KEY_OMARCHY_THEME, json).apply()
                        updateSnapshot { it.copy(themeVersion = it.themeVersion + 1) }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun startVisualizerMode() {
        stopAllCapture()
        activeMode = Mode.VISUALIZER
        startAsForeground(
            getString(R.string.status_visualizer),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )

        try {
            val v = Visualizer(0)
            val range = Visualizer.getCaptureSizeRange()
            v.captureSize = range[1].coerceAtMost(1024)
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.measurementMode = Visualizer.MEASUREMENT_MODE_NONE

            val rate = Visualizer.getMaxCaptureRate().coerceAtMost(30_000)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}

                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft == null) return
                    val bands = processor.processVisualizerFft(fft, samplingRate)
                    pushBands(bands)
                }
            }, rate, false, true)
            v.enabled = true
            visualizer = v
            updateSnapshot {
                it.copy(running = true, mode = Mode.VISUALIZER, clients = wsServer.clientCount, error = null)
            }
            requestTileUpdate()
        } catch (e: Exception) {
            stopAllCapture()
            updateSnapshot {
                it.copy(
                    running = false,
                    mode = Mode.NONE,
                    error = "Visualizer(0): ${e.message ?: e.javaClass.simpleName}"
                )
            }
            stopSelf()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCaptureMode(resultCode: Int, data: Intent) {
        stopAllCapture()
        activeMode = Mode.CAPTURE
        startAsForeground(
            getString(R.string.status_capture),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        try {
            val pm = getSystemService(MediaProjectionManager::class.java)
            val projection = pm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection is null")
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        stopAllCapture()
                        stopSelf()
                    }
                }
            }, mainHandler)
            mediaProjection = projection

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val sampleRate = 44100
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setBufferSizeInBytes(maxOf(minBuf, 4096))
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("AudioRecord init failed")
            }

            audioRecord = record
            record.startRecording()
            captureRunning.set(true)

            captureThread = Thread({
                val pcm = ShortArray(1024)
                while (captureRunning.get()) {
                    val read = record.read(pcm, 0, pcm.size)
                    if (read > 0) {
                        val bands = processor.processPcm16(pcm, read, sampleRate)
                        val now = System.currentTimeMillis()
                        if (now - lastPushMs >= 30L) {
                            lastPushMs = now
                            pushBands(bands)
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            }, "audio-capture").apply {
                isDaemon = true
                start()
            }

            updateSnapshot {
                it.copy(running = true, mode = Mode.CAPTURE, clients = wsServer.clientCount, error = null)
            }
            requestTileUpdate()
        } catch (e: Exception) {
            stopAllCapture()
            updateSnapshot {
                it.copy(
                    running = false,
                    mode = Mode.NONE,
                    error = "Playback Capture: ${e.message ?: e.javaClass.simpleName}"
                )
            }
            stopSelf()
        }
    }

    private fun pushBands(bands: FloatArray) {
        wsServer.broadcast(SpectrumProcessor.toJson(bands))
        updateSnapshot { it.copy(bands = bands) }
    }

    private fun stopAllCapture() {
        captureRunning.set(false)
        try {
            captureThread?.join(300)
        } catch (_: Exception) {
        }
        captureThread = null

        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        try {
            visualizer?.enabled = false
        } catch (_: Exception) {
        }
        try {
            visualizer?.release()
        } catch (_: Exception) {
        }
        visualizer = null

        processor.reset()
        activeMode = Mode.NONE
        updateSnapshot { it.copy(running = false, mode = Mode.NONE, bands = FloatArray(24)) }
        requestTileUpdate()
    }

    private fun requestTileUpdate() {
        try {
            TileService.requestListeningState(this, ComponentName(this, VisTileService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun startAsForeground(text: String, fgsType: Int) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, fgsType)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VisService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?,
                    getString(R.string.notif_stop),
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(ch)
    }

    private fun updateSnapshot(transform: (Snapshot) -> Snapshot) {
        val next = transform(current)
        current = next
        mainHandler.post {
            for (l in listeners) {
                l(next)
            }
        }
    }
}
