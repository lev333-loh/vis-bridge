package dev.visbridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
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
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private data class Palette(
        val isDark: Boolean,
        val label: String,
        val bg: Int,
        val surface: Int,
        val surfaceAlt: Int,
        val fg: Int,
        val muted: Int,
        val border: Int,
        val accent: Int,
        val onAccent: Int,
        val danger: Int,
        val dangerText: Int
    )

    private lateinit var palette: Palette
    private var selectedMode = VisService.Mode.VISUALIZER
    private var pendingStart = false
    private var appliedThemeVersion = -1
    private var useMaterialOnly = false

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
            errorText.text = getString(R.string.err_mic)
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
            errorText.text = getString(R.string.err_capture_cancel)
            errorText.visibility = View.VISIBLE
        }
    }

    private val stateListener: (VisService.Snapshot) -> Unit = { snap ->
        renderState(snap)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(VisService.PREFS_NAME, MODE_PRIVATE)
        useMaterialOnly = prefs.getString(VisService.KEY_THEME_SOURCE, "auto") == "material"
        appliedThemeVersion = VisService.current.themeVersion

        palette = resolvePalette(this)
        window.statusBarColor = palette.bg
        window.navigationBarColor = palette.bg
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !palette.isDark
            isAppearanceLightNavigationBars = !palette.isDark
        }

        val savedName = prefs.getString(VisService.KEY_MODE, VisService.Mode.VISUALIZER.name)
        selectedMode = if (savedName == VisService.Mode.CAPTURE.name) {
            VisService.Mode.CAPTURE
        } else {
            VisService.Mode.VISUALIZER
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
            setPadding(dp(20), dp(42), dp(20), dp(24))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.fg)
        }
        val titleParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        val themeChip = TextView(this).apply {
            text = palette.label
            textSize = 11f
            setTextColor(palette.muted)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = cardBg(palette.surface, palette.border, 10)
            setOnClickListener {
                val hasOmarchy = !prefs.getString(VisService.KEY_OMARCHY_THEME, null).isNullOrEmpty()
                if (hasOmarchy) {
                    val next = if (useMaterialOnly) "auto" else "material"
                    prefs.edit().putString(VisService.KEY_THEME_SOURCE, next).apply()
                    recreate()
                }
            }
        }

        headerRow.addView(title, titleParams)
        headerRow.addView(themeChip)

        val subtitle = TextView(this).apply {
            text = getString(R.string.subtitle)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.muted)
            setPadding(0, dp(4), 0, dp(22))
        }

        val modeLabel = TextView(this).apply {
            text = getString(R.string.capture_mode)
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(0, 0, 0, dp(8))
        }

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        modeVisBtn = Button(this).apply {
            text = getString(R.string.mode_visualizer)
            isAllCaps = false
            stateListAnimator = null
            setOnClickListener {
                selectedMode = VisService.Mode.VISUALIZER
                saveMode()
                updateModeButtons()
            }
        }
        modeCapBtn = Button(this).apply {
            text = getString(R.string.mode_capture)
            isAllCaps = false
            stateListAnimator = null
            setOnClickListener {
                selectedMode = VisService.Mode.CAPTURE
                saveMode()
                updateModeButtons()
            }
        }

        val btnParams1 = LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(8) }
        val btnParams2 = LinearLayout.LayoutParams(0, dp(46), 1f)
        modeRow.addView(modeVisBtn, btnParams1)
        modeRow.addView(modeCapBtn, btnParams2)

        val modeHint = TextView(this).apply {
            text = getString(R.string.mode_hint)
            textSize = 12f
            setTextColor(palette.muted)
            setPadding(0, dp(10), 0, dp(18))
        }

        previewView = SpectrumPreviewView(this, palette).apply {
            background = cardBg(palette.surface, palette.border, 16)
        }
        val previewParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(160)
        ).apply {
            bottomMargin = dp(18)
        }

        statusText = TextView(this).apply {
            text = getString(R.string.status_stopped)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.fg)
        }
        clientsText = TextView(this).apply {
            text = getString(R.string.clients_fmt, 0)
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(0, dp(4), 0, dp(14))
        }
        errorText = TextView(this).apply {
            textSize = 13f
            setTextColor(palette.danger)
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }

        toggleBtn = Button(this).apply {
            text = getString(R.string.btn_start)
            isAllCaps = false
            textSize = 16f
            stateListAnimator = null
            setTextColor(palette.onAccent)
            background = roundBg(palette.accent, 14)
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
            dp(54)
        ).apply {
            topMargin = dp(8)
        }

        root.addView(headerRow)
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

    private fun saveMode() {
        getSharedPreferences(VisService.PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(VisService.KEY_MODE, selectedMode.name)
            .apply()
    }

    private fun startSelectedMode() {
        pendingStart = false
        saveMode()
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
        if (!useMaterialOnly && snap.themeVersion != appliedThemeVersion) {
            appliedThemeVersion = snap.themeVersion
            recreate()
            return
        }

        if (snap.running && snap.mode != VisService.Mode.NONE) {
            selectedMode = snap.mode
            updateModeButtons()
        }

        statusText.text = when {
            snap.running && snap.mode == VisService.Mode.VISUALIZER -> getString(R.string.status_visualizer)
            snap.running && snap.mode == VisService.Mode.CAPTURE -> getString(R.string.status_capture)
            else -> getString(R.string.status_stopped)
        }
        clientsText.text = getString(R.string.clients_fmt, snap.clients)

        if (!snap.error.isNullOrBlank()) {
            errorText.text = snap.error
            errorText.visibility = View.VISIBLE
        } else {
            errorText.visibility = View.GONE
        }

        if (snap.running) {
            toggleBtn.text = getString(R.string.btn_stop)
            toggleBtn.setTextColor(palette.dangerText)
            toggleBtn.background = roundBg(palette.danger, 14)
        } else {
            toggleBtn.text = getString(R.string.btn_start)
            toggleBtn.setTextColor(palette.onAccent)
            toggleBtn.background = roundBg(palette.accent, 14)
        }
        modeVisBtn.isEnabled = !snap.running
        modeCapBtn.isEnabled = !snap.running

        previewView.updateBands(snap.bands)
    }

    private fun updateModeButtons() {
        val isVis = selectedMode == VisService.Mode.VISUALIZER
        modeVisBtn.background = if (isVis) {
            roundBg(palette.accent, 12)
        } else {
            cardBg(palette.surfaceAlt, palette.border, 12)
        }
        modeVisBtn.setTextColor(if (isVis) palette.onAccent else palette.muted)

        modeCapBtn.background = if (!isVis) {
            roundBg(palette.accent, 12)
        } else {
            cardBg(palette.surfaceAlt, palette.border, 12)
        }
        modeCapBtn.setTextColor(if (!isVis) palette.onAccent else palette.muted)
    }

    private fun resolvePalette(context: Context): Palette {
        val prefs = context.getSharedPreferences(VisService.PREFS_NAME, MODE_PRIVATE)
        if (!useMaterialOnly) {
            val raw = prefs.getString(VisService.KEY_OMARCHY_THEME, null)
            if (!raw.isNullOrEmpty()) {
                parseOmarchyPalette(raw)?.let { return it }
            }
        }

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fun sys(id: Int): Int = ContextCompat.getColor(context, id)
            return if (isDark) {
                Palette(
                    isDark = true,
                    label = getString(R.string.theme_material),
                    bg = sys(android.R.color.system_neutral1_900),
                    surface = sys(android.R.color.system_neutral1_800),
                    surfaceAlt = sys(android.R.color.system_neutral2_800),
                    fg = sys(android.R.color.system_neutral1_50),
                    muted = sys(android.R.color.system_neutral2_300),
                    border = sys(android.R.color.system_neutral2_700),
                    accent = sys(android.R.color.system_accent1_300),
                    onAccent = sys(android.R.color.system_neutral1_900),
                    danger = Color.parseColor("#E05D5D"),
                    dangerText = Color.WHITE
                )
            } else {
                Palette(
                    isDark = false,
                    label = getString(R.string.theme_material),
                    bg = sys(android.R.color.system_neutral1_50),
                    surface = sys(android.R.color.system_neutral1_100),
                    surfaceAlt = sys(android.R.color.system_neutral2_100),
                    fg = sys(android.R.color.system_neutral1_900),
                    muted = sys(android.R.color.system_neutral2_600),
                    border = sys(android.R.color.system_neutral2_200),
                    accent = sys(android.R.color.system_accent1_600),
                    onAccent = Color.WHITE,
                    danger = Color.parseColor("#C94A4A"),
                    dangerText = Color.WHITE
                )
            }
        }

        return if (isDark) {
            Palette(
                isDark = true,
                label = getString(R.string.theme_material),
                bg = Color.parseColor("#141316"),
                surface = Color.parseColor("#1E1C21"),
                surfaceAlt = Color.parseColor("#252329"),
                fg = Color.parseColor("#F1ECE6"),
                muted = Color.parseColor("#A59B8F"),
                border = Color.parseColor("#353139"),
                accent = Color.parseColor("#C4A582"),
                onAccent = Color.parseColor("#181512"),
                danger = Color.parseColor("#E05D5D"),
                dangerText = Color.WHITE
            )
        } else {
            Palette(
                isDark = false,
                label = getString(R.string.theme_material),
                bg = Color.parseColor("#F4ECE1"),
                surface = Color.parseColor("#EAE0D3"),
                surfaceAlt = Color.parseColor("#E2D6C6"),
                fg = Color.parseColor("#3D3328"),
                muted = Color.parseColor("#7D6E5D"),
                border = Color.parseColor("#CFC1AF"),
                accent = Color.parseColor("#7C634B"),
                onAccent = Color.WHITE,
                danger = Color.parseColor("#C94A4A"),
                dangerText = Color.WHITE
            )
        }
    }

    private fun parseOmarchyPalette(raw: String): Palette? {
        return try {
            val obj = JSONObject(raw)
            val bg = parseHex(obj.optString("bg")) ?: return null
            val fg = parseHex(obj.optString("fg")) ?: return null
            val accent = parseHex(obj.optString("accent")) ?: return null
            val mode = obj.optString("mode")
            val isDark = when (mode) {
                "dark" -> true
                "light" -> false
                else -> luminance(bg) < 0.48
            }

            val parsedSurface = parseHex(obj.optString("surface"))
            val surface = if (parsedSurface != null && parsedSurface != bg) {
                parsedSurface
            } else {
                blend(bg, fg, if (isDark) 0.08f else 0.06f)
            }

            val parsedSurfaceAlt = parseHex(obj.optString("surfaceAlt"))
            val surfaceAlt = if (parsedSurfaceAlt != null && parsedSurfaceAlt != bg) {
                parsedSurfaceAlt
            } else {
                blend(bg, fg, if (isDark) 0.14f else 0.10f)
            }

            val muted = parseHex(obj.optString("muted")) ?: blend(bg, fg, 0.58f)
            val parsedBorder = parseHex(obj.optString("border"))
            val border = if (parsedBorder != null && parsedBorder != bg) {
                parsedBorder
            } else {
                blend(bg, fg, 0.22f)
            }

            val danger = parseHex(obj.optString("danger"))
                ?: Color.parseColor(if (isDark) "#E05D5D" else "#C94A4A")

            val name = obj.optString("name").ifBlank { "Omarchy" }
            Palette(
                isDark = isDark,
                label = getString(R.string.theme_omarchy, name),
                bg = bg,
                surface = surface,
                surfaceAlt = surfaceAlt,
                fg = fg,
                muted = muted,
                border = border,
                accent = accent,
                onAccent = contrastText(accent),
                danger = danger,
                dangerText = contrastText(danger)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseHex(hex: String?): Int? {
        val s = hex?.trim() ?: return null
        if (!s.startsWith("#") || (s.length != 7 && s.length != 9)) return null
        return try {
            Color.parseColor(s)
        } catch (_: Exception) {
            null
        }
    }

    private fun luminance(colorInt: Int): Double {
        return (0.299 * Color.red(colorInt) +
            0.587 * Color.green(colorInt) +
            0.114 * Color.blue(colorInt)) / 255.0
    }

    private fun contrastText(bgColor: Int): Int {
        return if (luminance(bgColor) < 0.52) Color.WHITE else Color.parseColor("#181512")
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt()
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt()
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt()
        return Color.rgb(r, g, bl)
    }

    private fun roundBg(colorInt: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(colorInt)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun cardBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class SpectrumPreviewView(
        context: Context,
        private val palette: Palette
    ) : View(context) {
        private var bands = FloatArray(24)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.border
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val lowAccent = Color.argb(
                90,
                Color.red(palette.accent),
                Color.green(palette.accent),
                Color.blue(palette.accent)
            )
            barPaint.shader = LinearGradient(
                0f, h.toFloat(), 0f, 0f,
                lowAccent, palette.accent,
                Shader.TileMode.CLAMP
            )
        }

        fun updateBands(next: FloatArray) {
            bands = next
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pad = 28f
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
