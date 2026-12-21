package com.lingomac.core.llm

import java.io.ByteArrayOutputStream

data class SSEEvent(
    val event: String? = null,
    val data: String
)

class SSEParser {
    private var currentEvent: String? = null
    private val dataLines = mutableListOf<String>()

    /**
     * Feed a single line (without trailing '\n') and return a completed event when a blank line closes the block.
     */
    fun feedLine(rawLine: String): SSEEvent? {
        val line = if (rawLine.endsWith("\r")) rawLine.dropLast(1) else rawLine

        if (line.isEmpty()) {
            return flush()
        }
        if (line.startsWith(":")) {
            return null
        }
        if (line.startsWith("event:")) {
            currentEvent = line.substring(6).trim()
            return null
        }
        if (line.startsWith("data:")) {
            var value = line.substring(5)
            if (value.startsWith(" ")) {
                value = value.substring(1)
            }
            dataLines.add(value)
            return null
        }
        return null
    }

    fun flush(): SSEEvent? {
        if (dataLines.isEmpty()) {
            currentEvent = null
            return null
        }
        val payload = dataLines.joinToString("\n")
        val evt = SSEEvent(event = currentEvent, data = payload)
        currentEvent = null
        dataLines.clear()
        return evt
    }
}

/**
 * Byte-level SSE parser preserving empty lines (`\n\n` / `\r\n\r\n`) and safely handling multi-byte UTF-8 chunks.
 */
class SSEByteParser {
    private val lineBuffer = ByteArrayOutputStream(256)
    private val lineParser = SSEParser()

    fun feed(byte: Byte): SSEEvent? {
        return if (byte == 0x0A.toByte()) {
            val line = lineBuffer.toString(Charsets.UTF_8.name())
            lineBuffer.reset()
            lineParser.feedLine(line)
        } else {
            lineBuffer.write(byte.toInt() and 0xFF)
            null
        }
    }

    fun feedBytes(bytes: ByteArray, length: Int = bytes.size): List<SSEEvent> {
        val events = mutableListOf<SSEEvent>()
        for (i in 0 until length) {
            feed(bytes[i])?.let { events.add(it) }
        }
        return events
    }

    fun finish(): List<SSEEvent> {
        val events = mutableListOf<SSEEvent>()
        if (lineBuffer.size() > 0) {
            val line = lineBuffer.toString(Charsets.UTF_8.name())
            lineBuffer.reset()
            lineParser.feedLine(line)?.let { events.add(it) }
        }
        lineParser.flush()?.let { events.add(it) }
        return events
    }
}
