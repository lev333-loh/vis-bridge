package dev.visbridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private var selectedMode = VisService.Mode.VISUALIZER
    private var pendingStart = false

    private lateinit var statusText: TextView
    private lateinit var clientsText: TextView
    private lateinit var errorText: TextView
    private lateinit var modeVisBtn: Button
    private lateinit var modeCapBtn: Button
    private lateinit var toggleBtn: Button
    private lateinit var previewView: SpectrumPreviewView

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (pendingStart) {
                pendingStart = false
                startSelectedMode()
            }
        } else {
            pendingStart = false
            errorText.text = "Нужно разрешение на микрофон для Visualizer(0). Либо выбери Playback Capture."
            errorText.visibility = View.VISIBLE
        }
    }

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        if (pendingStart) {
            startSelectedMode()
        }
    }

    private val requestMediaProjection = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK && res.data != null) {
            val svc = Intent(this, VisService::class.java).apply {
                action = VisService.ACTION_START_CAPTURE
                putExtra(VisService.EXTRA_RESULT_CODE, res.resultCode)
                putExtra(VisService.EXTRA_RESULT_DATA, res.data)
            }
            ContextCompat.startForegroundService(this, svc)
        } else {
            errorText.text = "Захват аудио отменён."
            errorText.visibility = View.VISIBLE
        }
    }

    private val stateListener: (VisService.Snapshot) -> Unit = { snap ->
        renderState(snap)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            setPadding(dp(20), dp(40), dp(20), dp(24))
        }

        val title = TextView(this).apply {
            text = "VisBridge"
            textSize = 26f
            setTextColor(Color.parseColor("#F1F5F9"))
        }
        val subtitle = TextView(this).apply {
            text = "Локальный WebSocket: ws://127.0.0.1:18765"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(20))
        }

        val modeLabel = TextView(this).apply {
            text = "Режим захвата звука"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(8))
        }

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        modeVisBtn = Button(this).apply {
            text = "Visualizer (0)"
            isAllCaps = false
            setOnClickListener {
                selectedMode = VisService.Mode.VISUALIZER
                updateModeButtons()
            }
        }
        modeCapBtn = Button(this).apply {
            text = "Playback Capture"
            isAllCaps = false
            setOnClickListener {
                selectedMode = VisService.Mode.CAPTURE
                updateModeButtons()
            }
        }

        val btnParams1 = LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) }
        val btnParams2 = LinearLayout.LayoutParams(0, dp(44), 1f)
        modeRow.addView(modeVisBtn, btnParams1)
        modeRow.addView(modeCapBtn, btnParams2)

        val modeHint = TextView(this).apply {
            text = "Visualizer — без диалога записи экрана. Если на прошивке (напр. с Dolby) полосы стоят на нуле, переключи на Playback Capture."
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, dp(8), 0, dp(16))
        }

        previewView = SpectrumPreviewView(this).apply {
            background = roundBg("#181C24", 16)
        }
        val previewParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(150)
        ).apply {
            bottomMargin = dp(16)
        }

        statusText = TextView(this).apply {
            text = "Остановлен"
            textSize = 16f
            setTextColor(Color.parseColor("#E2E8F0"))
        }
        clientsText = TextView(this).apply {
            text = "Подключено виджетов: 0"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(12))
        }
        errorText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#FCA5A5"))
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }

        toggleBtn = Button(this).apply {
            text = "Запустить мост"
            isAllCaps = false
            textSize = 16f
            setTextColor(Color.parseColor("#0F172A"))
            background = roundBg("#38BDF8", 14)
            setOnClickListener {
                if (VisService.current.running) {
                    stopService(Intent(this@MainActivity, VisService::class.java))
                } else {
                    errorText.visibility = View.GONE
                    pendingStart = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        startSelectedMode()
                    }
                }
            }
        }
        val toggleParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52)
        ).apply {
            topMargin = dp(8)
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(modeLabel)
        root.addView(modeRow)
        root.addView(modeHint)
        root.addView(previewView, previewParams)
        root.addView(statusText)
        root.addView(clientsText)
        root.addView(errorText)
        root.addView(toggleBtn, toggleParams)

        setContentView(root)
        updateModeButtons()
    }

    override fun onStart() {
        super.onStart()
        VisService.addListener(stateListener)
    }

    override fun onStop() {
        VisService.removeListener(stateListener)
        super.onStop()
    }

    private fun startSelectedMode() {
        pendingStart = false
        if (selectedMode == VisService.Mode.VISUALIZER) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                pendingStart = true
                requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
            val svc = Intent(this, VisService::class.java).apply {
                action = VisService.ACTION_START_VISUALIZER
            }
            ContextCompat.startForegroundService(this, svc)
        } else {
            val pm = getSystemService(MediaProjectionManager::class.java)
            requestMediaProjection.launch(pm.createScreenCaptureIntent())
        }
    }

    private fun renderState(snap: VisService.Snapshot) {
        if (snap.running && snap.mode != VisService.Mode.NONE) {
            selectedMode = snap.mode
            updateModeButtons()
        }

        statusText.text = when {
            snap.running && snap.mode == VisService.Mode.VISUALIZER -> "Работает · Visualizer (0)"
            snap.running && snap.mode == VisService.Mode.CAPTURE -> "Работает · Playback Capture"
            else -> "Остановлен"
        }
        clientsText.text = "Подключено виджетов: ${snap.clients}"

        if (!snap.error.isNullOrBlank()) {
            errorText.text = snap.error
            errorText.visibility = View.VISIBLE
        } else {
            errorText.visibility = View.GONE
        }

        if (snap.running) {
            toggleBtn.text = "Остановить"
            toggleBtn.setTextColor(Color.parseColor("#F8FAFC"))
            toggleBtn.background = roundBg("#EF4444", 14)
        } else {
            toggleBtn.text = "Запустить мост"
            toggleBtn.setTextColor(Color.parseColor("#0F172A"))
            toggleBtn.background = roundBg("#38BDF8", 14)
        }
        modeVisBtn.isEnabled = !snap.running
        modeCapBtn.isEnabled = !snap.running

        previewView.updateBands(snap.bands)
    }

    private fun updateModeButtons() {
        val isVis = selectedMode == VisService.Mode.VISUALIZER
        modeVisBtn.background = roundBg(if (isVis) "#2563EB" else "#1E293B", 12)
        modeVisBtn.setTextColor(Color.parseColor(if (isVis) "#FFFFFF" else "#94A3B8"))

        modeCapBtn.background = roundBg(if (!isVis) "#2563EB" else "#1E293B", 12)
        modeCapBtn.setTextColor(Color.parseColor(if (!isVis) "#FFFFFF" else "#94A3B8"))
    }

    private fun roundBg(hex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(hex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class SpectrumPreviewView(context: Context) : View(context) {
        private var bands = FloatArray(24)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
        }
        private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
        }

        fun updateBands(next: FloatArray) {
            bands = next
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pad = 24f
            val w = width - pad * 2
            val h = height - pad * 2
            if (w <= 0 || h <= 0 || bands.isEmpty()) return

            val n = bands.size
            val gap = 6f
            val bw = ((w - gap * (n - 1)) / n).coerceAtLeast(2f)
            for (i in 0 until n) {
                val x = pad + i * (bw + gap)
                val v = bands[i].coerceIn(0f, 1f)
                val bh = (v * h).coerceAtLeast(6f)
                val paint = if (v > 0.01f) barPaint else idlePaint
                canvas.drawRoundRect(x, height - pad - bh, x + bw, height - pad, bw / 2f, bw / 2f, paint)
            }
        }
    }
}
