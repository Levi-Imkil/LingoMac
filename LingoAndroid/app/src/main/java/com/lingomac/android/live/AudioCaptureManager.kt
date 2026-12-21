package com.lingomac.android.live

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

class AudioCaptureManager(
    private val sampleRateHz: Int = 16_000
) {
    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null

    @Volatile
    private var muted: Boolean = false

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            _inputLevel.value = 0f
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        preferPhoneMic: Boolean = false,
        onChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()

        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRateHz, channelConfig, encoding)
        if (minBuf <= 0) {
            onError("设备不支持 16kHz PCM 麦克风采集")
            return
        }

        // ~100ms frame = sampleRateHz * 2 bytes * 0.1
        val frameBytes = (sampleRateHz * 2 / 10).coerceAtLeast(1024)
        val bufferSize = maxOf(minBuf * 2, frameBytes * 4)
        val audioSource = if (preferPhoneMic) {
            MediaRecorder.AudioSource.MIC
        } else {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        }

        val record = try {
            AudioRecord(
                audioSource,
                sampleRateHz,
                channelConfig,
                encoding,
                bufferSize
            )
        } catch (e: SecurityException) {
            onError("缺少麦克风录音权限，请在系统设置中授权。")
            return
        } catch (e: Exception) {
            onError("初始化麦克风失败：${e.message ?: "未知错误"}")
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onError("麦克风初始化失败（可能被其他应用占用）")
            return
        }

        val sessionId = record.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        audioRecord = record
        try {
            record.startRecording()
        } catch (e: Exception) {
            stop()
            onError("启动录音失败：${e.message ?: "未知错误"}")
            return
        }

        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(frameBytes)
            while (isActive && audioRecord === record) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    if (!muted) {
                        val copy = buffer.copyOf(read)
                        _inputLevel.value = computeNormalizedRms(copy)
                        onChunk(copy)
                    } else {
                        _inputLevel.value = 0f
                    }
                } else if (read < 0) {
                    onError("读取麦克风音频流失败 (code=$read)")
                    break
                }
            }
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        _inputLevel.value = 0f

        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        val record = audioRecord
        audioRecord = null
        if (record != null) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private fun computeNormalizedRms(pcm16: ByteArray): Float {
        val sampleCount = pcm16.size / 2
        if (sampleCount == 0) return 0f
        var sumSq = 0.0
        var idx = 0
        while (idx + 1 < pcm16.size) {
            val low = pcm16[idx].toInt() and 0xFF
            val high = pcm16[idx + 1].toInt()
            val sample = (high shl 8) or low
            val norm = sample / 32768.0
            sumSq += norm * norm
            idx += 2
        }
        val rms = sqrt(sumSq / sampleCount)
        return (rms * 3.2).toFloat().coerceIn(0f, 1f)
    }
}
