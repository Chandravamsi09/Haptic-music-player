package com.example

import android.content.Context
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlin.math.hypot

class HapticEngine(private val context: Context) {
    companion object {
        private const val TAG = "HapticEngine"
    }

    private var visualizer: Visualizer? = null
    
    // Configurable parameters
    var isEnabled: Boolean = true
    var hapticPreset: Preset = Preset.DRUM_PUNCH
    var sensitivityFactor: Double = 1.35 // Lower is more sensitive, higher requires higher peaks
    var lockoutMs: Long = 100L // Keeps vibrations crisp with dynamic locking

    // Internal state
    private var bassAverage = 0.0
    private var lastVibrationTime = 0L

    // Live frequency state updates for visualization
    var fftDataCallback: ((FloatArray) -> Unit)? = null

    enum class Preset {
        DRUM_PUNCH,
        SNARE_TICK,
        BASS_WAVE,
        TACTILE_PULSE
    }

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vibratorManager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun start(audioSessionId: Int) {
        stop()
        if (audioSessionId == 0) {
            Log.w(TAG, "Invalid audio session ID - cannot attach visualizer")
            return
        }
        try {
            val captureSize = Visualizer.getCaptureSizeRange()[1]
            visualizer = Visualizer(audioSessionId).apply {
                this.captureSize = captureSize
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                        // Not using waveform
                    }

                    override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft == null) return
                        processFft(fft, samplingRate)
                    }
                }, Visualizer.getMaxCaptureRate() / 2, false, true)
                enabled = true
            }
            Log.d(TAG, "Visualizer configured for dynamic audio session $audioSessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing visualizer: ${e.message}", e)
        }
    }

    fun stop() {
        try {
            visualizer?.apply {
                enabled = false
                release()
            }
            visualizer = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing visualizer: ${e.message}", e)
        }
    }

    private fun processFft(fft: ByteArray, samplingRate: Int) {
        val captureSize = fft.size
        if (captureSize < 16) return

        // 20Hz - 250Hz mapped bands (Skip DC at bin 0)
        val minBin = 1
        val maxBin = 8

        var currentBassEnergy = 0.0
        val magnitudes = FloatArray(maxBin - minBin + 1)

        for (k in minBin..maxBin) {
            val realIdx = 2 * k
            val imagIdx = 2 * k + 1
            if (imagIdx < captureSize) {
                val real = fft[realIdx].toDouble()
                val imag = fft[imagIdx].toDouble()
                val magnitude = hypot(real, imag)
                magnitudes[k - minBin] = magnitude.toFloat()
                currentBassEnergy += magnitude
            }
        }

        // Send frequency data to UI visualizer
        fftDataCallback?.invoke(magnitudes)

        if (!isEnabled) return

        // Smooth moving baseline threshold
        if (bassAverage == 0.0) {
            bassAverage = currentBassEnergy
        } else {
            bassAverage = 0.94 * bassAverage + 0.06 * currentBassEnergy
        }

        val dynamicThreshold = bassAverage * sensitivityFactor
        val currentTime = System.currentTimeMillis()

        // Sync vibration trigger based on peak thresholding and lockout delay
        if (currentBassEnergy > dynamicThreshold && (currentTime - lastVibrationTime) > lockoutMs) {
            lastVibrationTime = currentTime
            triggerVibration()
        }
    }

    private fun triggerVibration() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return

        try {
            when (hapticPreset) {
                Preset.DRUM_PUNCH -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(VibrationEffect.createOneShot(45, 255))
                    }
                }
                Preset.SNARE_TICK -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(VibrationEffect.createOneShot(15, 120))
                    }
                }
                Preset.TACTILE_PULSE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(VibrationEffect.createOneShot(30, 200))
                    }
                }
                Preset.BASS_WAVE -> {
                    val timings = longArrayOf(0, 75)
                    val amplitudes = intArrayOf(0, 190)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(75)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing vibration step: ${e.message}")
        }
    }
}
