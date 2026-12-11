import Foundation

public struct SSEEvent: Equatable, Sendable {
    public var event: String?
    public var data: String

    public init(event: String? = nil, data: String) {
        self.event = event
        self.data = data
    }
}

public struct SSEParser: Sendable {
    private var currentEvent: String?
    private var dataLines: [String] = []

    public init() {}

    /// Feed a single line (without trailing '\n') and return a completed event when a blank line closes the block.
    public mutating func feedLine(_ rawLine: String) -> SSEEvent? {
        let line = rawLine.hasSuffix("\r") ? String(rawLine.dropLast()) : rawLine

        if line.isEmpty {
            return flush()
        }

        if line.hasPrefix(":") {
            // SSE comment / keepalive
            return nil
        }

        if line.hasPrefix("event:") {
            currentEvent = line.dropFirst(6).trimmingCharacters(in: .whitespaces)
            return nil
        }

        if line.hasPrefix("data:") {
            var value = String(line.dropFirst(5))
            if value.hasPrefix(" ") {
                value.removeFirst()
            }
            dataLines.append(value)
            return nil
        }

        return nil
    }

    public mutating func flush() -> SSEEvent? {
        guard !dataLines.isEmpty else {
            currentEvent = nil
            return nil
        }
        let payload = dataLines.joined(separator: "\n")
        let evt = SSEEvent(event: currentEvent, data: payload)
        currentEvent = nil
        dataLines.removeAll(keepingCapacity: true)
        return evt
    }
}

/// Byte-level SSE parser that preserves empty lines (`\n\n` / `\r\n\r\n`),
/// avoiding Foundation's `AsyncBytes.lines` behavior which skips blank lines.
public struct SSEByteParser: Sendable {
    private var lineBuffer: [UInt8] = []
    private var lineParser = SSEParser()

    public init() {}

    public mutating func feed(_ byte: UInt8) -> SSEEvent? {
        if byte == 0x0A { // '\n'
            let line = String(decoding: lineBuffer, as: UTF8.self)
            lineBuffer.removeAll(keepingCapacity: true)
            return lineParser.feedLine(line)
        } else {
            lineBuffer.append(byte)
            return nil
        }
    }

    public mutating func finish() -> [SSEEvent] {
        var events: [SSEEvent] = []
        if !lineBuffer.isEmpty {
            let line = String(decoding: lineBuffer, as: UTF8.self)
            lineBuffer.removeAll(keepingCapacity: true)
            if let evt = lineParser.feedLine(line) {
                events.append(evt)
            }
        }
        if let trailing = lineParser.flush() {
            events.append(trailing)
        }
        return events
    }
}
