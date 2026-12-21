package com.lingomac.android.live

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AudioPlaybackManager(
    private val sampleRateHz: Int = 24_000
) {
    @Volatile
    private var audioTrack: AudioTrack? = null
    private var queue: Channel<ByteArray>? = null
    private var playbackJob: Job? = null

    @Volatile
    private var muted: Boolean = false

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            flush()
        }
    }

    fun start(scope: CoroutineScope) {
        stop()

        val channelMask = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding)
        if (minBuf <= 0) return

        // USAGE_MEDIA routes crisply to Bluetooth A2DP/LE Audio earbuds & wired headphones without call-mode degradation
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setChannelMask(channelMask)
            .setEncoding(encoding)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return

        val channel = Channel<ByteArray>(capacity = 64)
        audioTrack = track
        queue = channel
        runCatching { track.play() }

        playbackJob = scope.launch(Dispatchers.IO) {
            for (chunk in channel) {
                if (!isActive || audioTrack !== track) break
                if (!muted && chunk.isNotEmpty()) {
                    runCatching {
                        track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                    }
                }
            }
        }
    }

    fun enqueuePcm16(bytes: ByteArray) {
        if (muted || bytes.isEmpty()) return
        queue?.trySend(bytes)
    }

    fun flush() {
        val channel = queue
        while (channel != null && channel.tryReceive().isSuccess) {
            // Drain queued audio chunks immediately for barge-in interruption
        }
        audioTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        queue?.close()
        queue = null
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.release() }
        }
    }
}
