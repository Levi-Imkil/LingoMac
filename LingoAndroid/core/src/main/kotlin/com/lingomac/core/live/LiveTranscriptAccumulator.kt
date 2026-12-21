package com.lingomac.core.live

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class LiveTranscriptAccumulator {
    private val lock = ReentrantLock()
    private val segments = mutableListOf<LiveTranscriptSegment>()
    private val activeSource = StringBuilder()
    private val activeTranslated = StringBuilder()

    fun apply(event: LiveServerEvent): Pair<LiveTranscriptSnapshot, LiveTranscriptSegment?> = lock.withLock {
        var committed: LiveTranscriptSegment? = null

        when (event) {
            is LiveServerEvent.InputTranscriptDelta -> {
                if (event.isFinal) {
                    activeSource.clear()
                    activeSource.append(event.text.trim())
                } else {
                    activeSource.append(event.text)
                }
            }
            is LiveServerEvent.OutputTextDelta -> {
                if (event.isFinal) {
                    activeTranslated.clear()
                    activeTranslated.append(event.text.trim())
                } else {
                    activeTranslated.append(event.text)
                }
            }
            is LiveServerEvent.TurnComplete -> {
                val src = activeSource.toString().trim()
                val dst = activeTranslated.toString().trim()
                if (src.isNotEmpty() || dst.isNotEmpty()) {
                    val seg = LiveTranscriptSegment(
                        sourceText = src,
                        translatedText = dst,
                        isFinal = true
                    )
                    segments.add(seg)
                    committed = seg
                }
                activeSource.clear()
                activeTranslated.clear()
            }
            else -> Unit
        }

        val snapshot = LiveTranscriptSnapshot(
            segments = segments.toList(),
            activeSourceText = activeSource.toString(),
            activeTranslatedText = activeTranslated.toString()
        )
        snapshot to committed
    }

    fun snapshot(): LiveTranscriptSnapshot = lock.withLock {
        LiveTranscriptSnapshot(
            segments = segments.toList(),
            activeSourceText = activeSource.toString(),
            activeTranslatedText = activeTranslated.toString()
        )
    }

    fun clear(): LiveTranscriptSnapshot = lock.withLock {
        segments.clear()
        activeSource.clear()
        activeTranslated.clear()
        LiveTranscriptSnapshot()
    }
}
