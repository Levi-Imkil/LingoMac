import Foundation
import Network

public enum LocalBridgeStatus: Equatable, Sendable {
    case stopped
    case starting
    case running(port: UInt16)
    case failed(String)

    public var displayText: String {
        switch self {
        case .stopped: return "已停止"
        case .starting: return "启动中..."
        case .running(let port): return "运行中 (127.0.0.1:\(port))"
        case .failed(let reason): return "启动失败：\(reason)"
        }
    }
}

public final class LocalBridgeServer: @unchecked Sendable {
    private let router: BridgeRouter
    private let queue = DispatchQueue(label: "com.lingomac.bridge.server", qos: .userInitiated)
    private var listener: NWListener?
    private let maxBodySize = 2 * 1024 * 1024 // 2MB

    public var onStatusChange: (@Sendable (LocalBridgeStatus) -> Void)?

    public init(router: BridgeRouter) {
        self.router = router
    }

    public func start(port: UInt16) {
        queue.async { [weak self] in
            guard let self else { return }
            self.stopOnQueue()

            guard let nwPort = NWEndpoint.Port(rawValue: port) else {
                self.notify(.failed("无效端口号 \(port)"))
                return
            }

            let params = NWParameters.tcp
            params.allowLocalEndpointReuse = true
            params.requiredLocalEndpoint = NWEndpoint.hostPort(
                host: .ipv4(.loopback),
                port: nwPort
            )

            do {
                let listener = try NWListener(using: params)
                self.listener = listener
                self.notify(.starting)

                listener.stateUpdateHandler = { [weak self] state in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        let actualPort = listener.port?.rawValue ?? port
                        self.notify(.running(port: actualPort))
                    case .failed(let error):
                        self.notify(.failed(error.localizedDescription))
                        self.stopOnQueue()
                    case .cancelled:
                        self.notify(.stopped)
                    default:
                        break
                    }
                }

                listener.newConnectionHandler = { [weak self] connection in
                    self?.handleConnection(connection)
                }

                listener.start(queue: self.queue)
            } catch {
                self.notify(.failed(error.localizedDescription))
            }
        }
    }

    public func stop() {
        queue.async { [weak self] in
            self?.stopOnQueue()
        }
    }

    private func stopOnQueue() {
        listener?.stateUpdateHandler = nil
        listener?.newConnectionHandler = nil
        listener?.cancel()
        listener = nil
        notify(.stopped)
    }

    private func notify(_ status: LocalBridgeStatus) {
        onStatusChange?(status)
    }

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        receiveLoop(connection: connection, buffer: Data(), expectedTotalLength: nil)
    }

    private func receiveLoop(connection: NWConnection, buffer: Data, expectedTotalLength: Int?) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }

            if error != nil {
                connection.cancel()
                return
            }

            var accumulated = buffer
            if let data {
                accumulated.append(data)
            }

            if accumulated.count > self.maxBodySize + 32_768 {
                let resp = BridgeHTTPResponse.error(
                    statusCode: 413,
                    statusText: "Payload Too Large",
                    message: "请求体超过大小限制"
                )
                self.sendAndClose(resp, over: connection)
                return
            }

            var totalNeeded = expectedTotalLength
            if totalNeeded == nil {
                let separator = Data("\r\n\r\n".utf8)
                if let sepRange = accumulated.range(of: separator) {
                    let headerEnd = sepRange.upperBound
                    let headerData = accumulated[..<sepRange.lowerBound]
                    let contentLength = Self.extractContentLength(from: headerData) ?? 0
                    if contentLength < 0 {
                        let resp = BridgeHTTPResponse.error(
                            statusCode: 400,
                            statusText: "Bad Request",
                            message: "无效的 Content-Length"
                        )
                        self.sendAndClose(resp, over: connection)
                        return
                    }
                    if contentLength > self.maxBodySize {
                        let resp = BridgeHTTPResponse.error(
                            statusCode: 413,
                            statusText: "Payload Too Large",
                            message: "请求体超过大小限制"
                        )
                        self.sendAndClose(resp, over: connection)
                        return
                    }
                    totalNeeded = headerEnd + contentLength
                }
            }

            if let needed = totalNeeded, accumulated.count >= needed {
                let requestData = accumulated.prefix(needed)
                self.dispatchRequest(Data(requestData), over: connection)
                return
            }

            if isComplete {
                if !accumulated.isEmpty {
                    self.dispatchRequest(accumulated, over: connection)
                } else {
                    connection.cancel()
                }
                return
            }

            self.receiveLoop(connection: connection, buffer: accumulated, expectedTotalLength: totalNeeded)
        }
    }

    private func dispatchRequest(_ data: Data, over connection: NWConnection) {
        guard let request = BridgeHTTPRequest.parse(from: data) else {
            let resp = BridgeHTTPResponse.error(
                statusCode: 400,
                statusText: "Bad Request",
                message: "无法解析 HTTP 请求"
            )
            sendAndClose(resp, over: connection)
            return
        }

        let router = self.router
        Task {
            let response = await router.handle(request)
            self.sendAndClose(response, over: connection)
        }
    }

    private func sendAndClose(_ response: BridgeHTTPResponse, over connection: NWConnection) {
        let raw = response.serialize()
        connection.send(content: raw, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private static func extractContentLength(from headerData: Data) -> Int? {
        guard let str = String(data: headerData, encoding: .utf8) else { return nil }
        for line in str.components(separatedBy: "\r\n") {
            let lower = line.lowercased()
            if lower.hasPrefix("content-length:") {
                let value = line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)
                return Int(value)
            }
        }
        return nil
    }
}
