package dev.visbridge

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class SpectrumProcessor(val bandCount: Int = 24) {
    private val smooth = FloatArray(bandCount)
    private var agcPeak = 0.25f

    private val fftSize = 1024
    private val hann = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)

    @Synchronized
    fun processVisualizerFft(fft: ByteArray, rawSampleRate: Int): FloatArray {
        val sampleRateHz = if (rawSampleRate > 200_000) rawSampleRate / 1000f else rawSampleRate.toFloat()
        val bins = fft.size / 2
        if (bins < 4) return smooth.copyOf()

        val mags = FloatArray(bins)
        mags[0] = kotlin.math.abs(fft[0].toFloat()) / 128f
        for (k in 1 until bins) {
            val r = fft[2 * k].toFloat()
            val i = fft[2 * k + 1].toFloat()
            mags[k] = hypot(r, i) / 128f
        }
        return mapToBands(mags, fft.size, sampleRateHz)
    }

    @Synchronized
    fun processPcm16(pcm: ShortArray, count: Int, sampleRateHz: Int): FloatArray {
        val n = min(count, fftSize)
        for (i in 0 until n) {
            re[i] = (pcm[i].toFloat() / 32768f) * hann[i]
            im[i] = 0f
        }
        for (i in n until fftSize) {
            re[i] = 0f
            im[i] = 0f
        }

        fftRadix2(re, im)

        val bins = fftSize / 2
        val mags = FloatArray(bins)
        val scale = 2f / fftSize
        for (k in 1 until bins) {
            mags[k] = hypot(re[k], im[k]) * scale * 3.5f
        }
        return mapToBands(mags, fftSize, sampleRateHz.toFloat())
    }

    @Synchronized
    fun reset() {
        smooth.fill(0f)
        agcPeak = 0.25f
    }

    private fun mapToBands(mags: FloatArray, fftLen: Int, sampleRateHz: Float): FloatArray {
        val minFreq = 45.0
        val maxFreq = min(14000.0, (sampleRateHz / 2f) * 0.92)
        val rawBands = FloatArray(bandCount)
        var frameMax = 0f

        for (b in 0 until bandCount) {
            val f0 = minFreq * (maxFreq / minFreq).pow(b.toDouble() / bandCount)
            val f1 = minFreq * (maxFreq / minFreq).pow((b + 1).toDouble() / bandCount)
            val k0 = max(1, ((f0 * fftLen) / sampleRateHz).toInt())
            val k1 = max(k0, min(mags.size - 1, ((f1 * fftLen) / sampleRateHz).toInt()))

            var peak = 0f
            var sum = 0f
            var cnt = 0
            for (k in k0..k1) {
                val m = mags[k]
                if (m > peak) peak = m
                sum += m
                cnt++
            }
            val combined = if (cnt > 0) peak * 0.65f + (sum / cnt) * 0.35f else 0f
            // Subtle high-frequency lift so treble isn't buried under bass.
            val tilt = 1f + (b.toFloat() / bandCount) * 0.85f
            val valLog = ln(1f + combined * tilt * 12f)
            rawBands[b] = valLog
            if (valLog > frameMax) frameMax = valLog
        }

        agcPeak = max(0.18f, max(agcPeak * 0.992f, frameMax))
        val normScale = 1f / agcPeak

        for (b in 0 until bandCount) {
            val normalized = if (frameMax < 0.015f) {
                0f
            } else {
                (rawBands[b] * normScale).coerceIn(0f, 1f)
            }
            val prev = smooth[b]
            smooth[b] = if (normalized > prev) {
                prev + (normalized - prev) * 0.72f
            } else {
                prev + (normalized - prev) * 0.24f
            }
            if (smooth[b] < 0.005f) smooth[b] = 0f
        }
        return smooth.copyOf()
    }

    private fun fftRadix2(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenR = cos(ang).toFloat()
            val wLenI = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        fun toJson(bands: FloatArray): String {
            val sb = StringBuilder(bands.size * 6 + 2)
            sb.append('[')
            for (i in bands.indices) {
                if (i > 0) sb.append(',')
                val q = (bands[i].coerceIn(0f, 1f) * 100f).roundToInt()
                when {
                    q == 0 -> sb.append('0')
                    q == 100 -> sb.append('1')
                    else -> {
                        sb.append("0.")
                        if (q < 10) sb.append('0')
                        sb.append(q)
                    }
                }
            }
            sb.append(']')
            return sb.toString()
        }
    }
}
