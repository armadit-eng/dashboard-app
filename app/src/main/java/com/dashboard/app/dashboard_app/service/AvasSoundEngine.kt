package com.dashboard.app.dashboard_app.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.dashboard.app.dashboard_app.model.AvasPreset
import com.dashboard.app.dashboard_app.model.AvasSpeedMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class AvasSoundEngine(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    companion object {
        private const val SAMPLE_RATE = 22_050
        private const val CHUNK_SAMPLES = 512
        private const val TWO_PI = 2.0 * PI
    }

    @Volatile
    private var enabled = false

    @Volatile
    private var preset = AvasPreset.CYBER

    @Volatile
    private var speedMode = AvasSpeedMode.AUTO_28

    @Volatile
    private var volumeFrac = 0.65

    @Volatile
    private var liveSpeedKmh = 0.0

    @Volatile
    private var liveThrottleFrac = 0.0

    @Volatile
    private var testStartMs = 0L

    private var audioJob: Job? = null

    fun isTestActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val start = testStartMs
        return start > 0L && (nowMs - start) in 0L..4_200L
    }

    fun updateConfig(enabled: Boolean, preset: AvasPreset, speedMode: AvasSpeedMode, volumePct: Int) {
        this.enabled = enabled
        this.preset = preset
        this.speedMode = speedMode
        this.volumeFrac = (volumePct.coerceIn(10, 100)) / 100.0
        syncLoop()
    }

    fun updateTelemetry(speedKmh: Double, throttlePct: Double?) {
        val s = speedKmh.coerceAtLeast(0.0)
        liveSpeedKmh = s
        liveThrottleFrac = throttlePct?.let { (it / 100.0).coerceIn(0.0, 1.0) } ?: (s / 55.0).coerceIn(0.0, 1.0)
    }

    fun triggerTestSweep() {
        testStartMs = System.currentTimeMillis()
        syncLoop()
    }

    fun stopAll() {
        enabled = false
        testStartMs = 0L
        audioJob?.cancel()
        audioJob = null
    }

    private fun syncLoop() {
        val shouldRun = enabled || isTestActive()
        if (shouldRun && audioJob?.isActive != true) {
            startAudioLoop()
        }
    }

    private fun startAudioLoop() {
        audioJob?.cancel()
        audioJob = scope.launch(Dispatchers.Default) {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_SAMPLES * 4)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return@launch

            val buffer = ShortArray(CHUNK_SAMPLES)
            var p1 = 0.0
            var p2 = 0.0
            var p3 = 0.0
            var lpState = 0.0
            var hpState = 0.0
            var prevInput = 0.0
            var smoothGain = 0.0

            try {
                track.play()
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val testing = isTestActive(now)
                    if (!testing && testStartMs > 0L) {
                        testStartMs = 0L
                    }
                    if (!enabled && !testing) {
                        if (smoothGain < 0.002) break
                    }

                    val spd: Double
                    val thr: Double
                    if (testing) {
                        val elapsedSec = (now - testStartMs) / 1000.0
                        val ramp = if (elapsedSec < 2.2) (elapsedSec / 2.2) else max(0.0, 1.0 - (elapsedSec - 2.2) / 2.0)
                        spd = ramp * 40.0
                        thr = ramp * 0.85
                    } else {
                        spd = liveSpeedKmh
                        thr = liveThrottleFrac
                    }

                    val active = testing || (enabled && (spd >= 0.5 || thr >= 0.04))
                    val targetGainFactor = if (active) {
                        val rampIn = if (spd < 0.5 && thr >= 0.04) 0.35 else min(1.0, max(0.25, spd / 5.0))
                        if (!testing && speedMode == AvasSpeedMode.AUTO_28) {
                            val fadeOut = if (spd <= 25.0) 1.0 else max(0.0, 1.0 - (spd - 25.0) / 6.0)
                            rampIn * fadeOut
                        } else {
                            rampIn
                        }
                    } else 0.0

                    val targetMaster = if (active) (volumeFrac * 0.38 * targetGainFactor).coerceIn(0.0, 0.45) else 0.0
                    val curPreset = preset

                    val f1: Double
                    val r2: Double
                    val r3: Double
                    val g1: Double
                    val g2: Double
                    val g3: Double
                    val cutoffHz: Double
                    when (curPreset) {
                        AvasPreset.SPORT -> {
                            f1 = 68.0 + spd * 5.8 + thr * 28.0
                            r2 = 2.0
                            r3 = 0.5
                            g1 = 0.45
                            g2 = 0.32 + thr * 0.15
                            g3 = 0.25
                            cutoffHz = 260.0 + spd * 34.0 + thr * 180.0
                        }
                        AvasPreset.CHIME -> {
                            f1 = 112.0 + spd * 3.1 + thr * 8.0
                            r2 = 1.5
                            r3 = 2.0
                            g1 = 0.45
                            g2 = 0.28
                            g3 = 0.18
                            cutoffHz = 580.0 + spd * 14.0
                        }
                        AvasPreset.CYBER -> {
                            f1 = 74.0 + spd * 4.7 + thr * 18.0
                            r2 = 2.0
                            r3 = 1.498
                            g1 = 0.50
                            g2 = 0.26 + thr * 0.12
                            g3 = 0.22
                            cutoffHz = 380.0 + spd * 26.0 + thr * 120.0
                        }
                    }

                    val lpAlpha = (1.0 - kotlin.math.exp(-TWO_PI * cutoffHz.coerceIn(120.0, 4200.0) / SAMPLE_RATE)).coerceIn(0.02, 0.9)
                    val dp1 = TWO_PI * f1 / SAMPLE_RATE
                    val dp2 = TWO_PI * (f1 * r2) / SAMPLE_RATE
                    val dp3 = TWO_PI * (f1 * r3) / SAMPLE_RATE

                    for (i in 0 until CHUNK_SAMPLES) {
                        smoothGain += (targetMaster - smoothGain) * 0.008
                        val s1 = when (curPreset) {
                            AvasPreset.SPORT -> (p1 / PI) - 1.0 // sawtooth
                            else -> sin(p1)
                        }
                        val s2 = when (curPreset) {
                            AvasPreset.CHIME -> sin(p2)
                            else -> 1.0 - (2.0 / PI) * abs(p2 - PI) // triangle-like
                        }
                        val s3 = sin(p3)

                        val raw = s1 * g1 + s2 * g2 + s3 * g3
                        lpState += (raw - lpState) * lpAlpha
                        val shaped = if (curPreset == AvasPreset.SPORT) {
                            hpState = 0.94 * (hpState + lpState - prevInput)
                            prevInput = lpState
                            hpState
                        } else {
                            lpState
                        }

                        val sample = (shaped * smoothGain * 26_000.0).toInt().coerceIn(-32_767, 32_767)
                        buffer[i] = sample.toShort()

                        p1 = (p1 + dp1) % TWO_PI
                        p2 = (p2 + dp2) % TWO_PI
                        p3 = (p3 + dp3) % TWO_PI
                    }
                    track.write(buffer, 0, buffer.size)
                }
            } finally {
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
                audioJob = null
            }
        }
    }
}
