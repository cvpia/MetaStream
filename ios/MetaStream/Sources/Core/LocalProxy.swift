import Foundation
import Darwin

/// Loopback HTTP proxy on 127.0.0.1 that injects the session Cookie and a fixed
/// User-Agent into upstream MetaStream requests. 302 responses are passed through
/// so the player fetches 115 CDN directly with the same User-Agent it used here.
final class LocalProxy {
    static let shared = LocalProxy()

    private var listenFd: Int32 = -1
    private(set) var port: UInt16 = 0
    private var started = false
    private let startLock = NSLock()
    private let isoLock = NSLock()
    private var activeISO: (id: String, client: ISOStreamClient)?
    private let streamRouter = ProxyStreamRouter()
    // One shared URLSession reuses connections across HTTP range requests
    // instead of building a throwaway session per connection.
    private lazy var streamSession: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 300
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.httpShouldSetCookies = false
        return URLSession(configuration: config, delegate: self.streamRouter, delegateQueue: nil)
    }()

    private init() {}

    func startIfNeeded() {
        startLock.lock()
        defer { startLock.unlock() }
        if started { return }

        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return }

        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, socklen_t(MemoryLayout<Int32>.size))
        #if os(iOS)
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        #endif

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: in_addr_t(INADDR_LOOPBACK).bigEndian)

        let bindRes = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                bind(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindRes == 0, listen(fd, 64) == 0 else {
            close(fd)
            return
        }

        var bound = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        withUnsafeMutablePointer(to: &bound) { ptr in
            _ = ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                getsockname(fd, sa, &len)
            }
        }
        let p = UInt16(bigEndian: bound.sin_port)
        listenFd = fd
        port = p
        started = true

        let t = Thread { [weak self] in self?.acceptLoop(fd) }
        t.name = "MetaStream.LocalProxy.Accept"
        t.qualityOfService = .userInitiated
        t.start()
        NSLog("[LocalProxy] listening on 127.0.0.1:\(p)")
    }

    private func acceptLoop(_ fd: Int32) {
        while true {
            var sa = sockaddr()
            var len = socklen_t(MemoryLayout<sockaddr>.size)
            let client = accept(fd, &sa, &len)
            if client < 0 {
                Thread.sleep(forTimeInterval: 0.05)
                continue
            }
            var one: Int32 = 1
            #if os(iOS)
            setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
            #endif
            var tv = timeval(tv_sec: 180, tv_usec: 0)
            setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
            setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            DispatchQueue.global(qos: .userInitiated).async { self.handleConnection(client) }
        }
    }

    func localURL(pathOrRemote: String) -> String? {
        startIfNeeded()
        guard port != 0 else { return nil }
        let full = APIClient.shared.resolve(pathOrRemote)
        guard let comps = URLComponents(string: full), port > 0 else { return nil }
        var s = "http://127.0.0.1:\(port)\(comps.percentEncodedPath)"
        if let q = comps.percentEncodedQuery, !q.isEmpty { s += "?\(q)" }
        return s
    }

    func isoLocalURL(id: String) -> String? {
        startIfNeeded()
        guard port != 0 else { return nil }
        return "http://127.0.0.1:\(port)/iso-local/\(MetaAPI.enc(id))"
    }

    func closeISO(id: String) {
        isoLock.lock()
        let current = activeISO
        if current?.id == id { activeISO = nil }
        isoLock.unlock()
        if current?.id == id { current?.client.invalidate() }
    }

    private func isoClient(id: String) -> ISOStreamClient {
        isoLock.lock()
        if let active = activeISO, active.id == id {
            isoLock.unlock()
            return active.client
        }
        let previous = activeISO
        let client = ISOStreamClient(id: id)
        activeISO = (id, client)
        isoLock.unlock()
        previous?.client.invalidate()
        return client
    }

    private func sendAll(fd: Int32, data: Data) -> Bool {
        return data.withUnsafeBytes { rawPtr -> Bool in
            guard let base = rawPtr.baseAddress else { return true }
            var sent = 0
            while sent < data.count {
                let n = send(fd, base.advanced(by: sent), data.count - sent, 0)
                if n < 0 {
                    if errno == EINTR { continue }
                    return false
                }
                if n == 0 { return false }
                sent += n
            }
            return true
        }
    }

    private func sendString(fd: Int32, _ s: String) -> Bool {
        guard let d = s.data(using: .utf8) else { return false }
        return sendAll(fd: fd, data: d)
    }

    private func handleConnection(_ fd: Int32) {
        defer { close(fd) }
        let reader = LineReader(fd: fd)
        guard let requestLine = reader.readLine() else { return }
        let parts = requestLine.components(separatedBy: " ")
        guard parts.count >= 2, parts[0].uppercased() == "GET" || parts[0].uppercased() == "HEAD" else {
            _ = sendString(fd: fd, "HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
            return
        }
        var rangeHeader = ""
        while let line = reader.readLine() {
            if line.isEmpty { break }
            let lower = line.lowercased()
            if lower.hasPrefix("range:") {
                rangeHeader = line[line.index(line.startIndex, offsetBy: 6)...].trimmingCharacters(in: .whitespaces)
            }
        }

        let target = parts[1]
        if target == "/healthz" {
            let body = Data("ok".utf8)
            _ = sendString(fd: fd, "HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n")
            _ = sendAll(fd: fd, data: body)
            return
        }

        if target.hasPrefix("/iso-local/") {
            let rawID = String(target.dropFirst("/iso-local/".count))
            let id = rawID.removingPercentEncoding ?? rawID
            handleISOConnection(fd: fd, id: id, rangeHeader: rangeHeader, head: parts[0].uppercased() == "HEAD")
            return
        }

        guard target.hasPrefix("/"), let upstream = URL(string: APIClient.shared.server + target) else {
            _ = sendString(fd: fd, "HTTP/1.0 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            return
        }

        var req = URLRequest(url: upstream, timeoutInterval: 300)
        req.httpMethod = parts[0].uppercased()
        req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        let cookie = APIClient.shared.cookieHeader()
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        req.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if !rangeHeader.isEmpty { req.setValue(rangeHeader, forHTTPHeaderField: "Range") }

        let state = StreamState(upstreamHost: upstream.host ?? "", rangeHeader: rangeHeader)
        let task = streamSession.dataTask(with: req)
        streamRouter.register(task: task, state: state)
        task.resume()

        // Wait for response headers (or timeout/error)
        state.cond.lock()
        let deadline = Date(timeIntervalSinceNow: 150)
        while state.response == nil && !state.done {
            if state.cond.wait(until: deadline) == false { break }
        }
        state.cond.unlock()

        guard let resp = state.response else {
            _ = sendString(fd: fd, "HTTP/1.0 502 Bad Gateway\r\nContent-Type: text/plain;charset=utf-8\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            task.cancel()
            return
        }

        let code = resp.statusCode

        // Note: URLSession follows 302 redirects internally (preserving User-Agent via delegate),
        // so here we normally receive 200 / 206 with video bytes.
        // Regular response: forward selected headers and stream body with backpressure.
        let contentLength = resp.value(forHTTPHeaderField: "Content-Length")
        let contentRange = resp.value(forHTTPHeaderField: "Content-Range")
        let pathOnly = target.components(separatedBy: "?").first ?? ""
        let isProgressiveStream = pathOnly.hasSuffix("/stream")
        var fixedLength: Int? = nil
        if let cl = contentLength, !isProgressiveStream, let clNum = Int(cl), clNum >= 0 {
            fixedLength = clNum
        }
        let proto = fixedLength != nil ? "HTTP/1.1" : "HTTP/1.0"
        var headerLines: [String] = ["\(proto) \(code) \(HTTPURLResponse.localizedString(forStatusCode: code))"]
        if let ct = resp.value(forHTTPHeaderField: "Content-Type") { headerLines.append("Content-Type: \(ct)") }
        else { headerLines.append("Content-Type: video/mp4") }
        if let clNum = fixedLength { headerLines.append("Content-Length: \(clNum)") }
        if let cr = contentRange { headerLines.append("Content-Range: \(cr)") }
        headerLines.append("Accept-Ranges: bytes")
        headerLines.append("Connection: close")
        headerLines.append("")
        headerLines.append("")

        guard sendString(fd: fd, headerLines.joined(separator: "\r\n")) else {
            task.cancel()
            return
        }

        if parts[0].uppercased() == "HEAD" { task.cancel(); return }

        while true {
            state.cond.lock()
            while state.pendingData.isEmpty && !state.done {
                if state.cond.wait(until: Date(timeIntervalSinceNow: 180)) == false {
                    state.cond.unlock()
                    task.cancel()
                    return
                }
            }
            let chunks = state.pendingData
            state.pendingData.removeAll(keepingCapacity: true)
            let chunkBytes = chunks.reduce(0) { $0 + $1.count }
            state.bufferedBytes = max(0, state.bufferedBytes - chunkBytes)
            let finished = state.done
            let shouldResume = state.suspended && state.bufferedBytes < 2 * 1024 * 1024
            if shouldResume {
                state.suspended = false
            }
            state.cond.unlock()

            for chunk in chunks {
                if !sendAll(fd: fd, data: chunk) {
                    task.cancel()
                    return
                }
            }
            if shouldResume { state.resumeTask() }
            if finished { break }
        }
    }

    private func handleISOConnection(fd: Int32, id: String, rangeHeader: String, head: Bool) {
        let client = isoClient(id: id)
        let plan: ISOClientPlan
        do {
            plan = try client.currentPlan()
        } catch {
            let message = error.localizedDescription
            let body = Data(message.utf8)
            _ = sendString(fd: fd, "HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain;charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n")
            if !head { _ = sendAll(fd: fd, data: body) }
            return
        }

        var start: Int64 = 0
        var end = plan.size - 1
        var status = 200
        if !rangeHeader.isEmpty {
            status = 206
            let value = rangeHeader.replacingOccurrences(of: "bytes=", with: "").trimmingCharacters(in: .whitespaces)
            let parts = value.split(separator: "-", omittingEmptySubsequences: false)
            if parts.count == 2, let first = Int64(parts[0]), !parts[1].isEmpty, let last = Int64(parts[1]) {
                start = first
                end = min(last, plan.size - 1)
            } else if parts.count == 2, let first = Int64(parts[0]), parts[1].isEmpty {
                start = first
            } else if parts.count == 2, parts[0].isEmpty, let suffix = Int64(parts[1]), suffix > 0 {
                start = max(0, plan.size - suffix)
            } else {
                start = -1
            }
            if start < 0 || start >= plan.size || end < start {
                _ = sendString(fd: fd, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */\(plan.size)\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                return
            }
        }
        let length = end - start + 1
        var headers = ["HTTP/1.1 \(status) \(HTTPURLResponse.localizedString(forStatusCode: status))",
                       "Content-Type: \(plan.mimeType)",
                       "Content-Length: \(length)",
                       "Accept-Ranges: bytes"]
        if status == 206 { headers.append("Content-Range: bytes \(start)-\(end)/\(plan.size)") }
        headers.append("Connection: close")
        headers.append("")
        headers.append("")
        guard sendString(fd: fd, headers.joined(separator: "\r\n")), !head else { return }

        var position = start
        while position <= end {
            let count = min(256 * 1024, Int(end - position + 1))
            do {
                let data = try client.read(at: position, maxCount: count)
                if data.isEmpty || !sendAll(fd: fd, data: data) { return }
                position += Int64(data.count)
            } catch {
                return
            }
        }
    }
}

private final class LineReader {
    private let fd: Int32
    private var buf: [UInt8] = []
    private var pos = 0
    private var eof = false

    init(fd: Int32) { self.fd = fd }

    func readLine() -> String? {
        while true {
            if let nl = buf[pos...].firstIndex(of: 10) {
                var line = Array(buf[pos..<nl])
                pos = nl + 1
                if line.last == 13 { line.removeLast() }
                return String(bytes: line, encoding: .utf8) ?? ""
            }
            if pos > 0 {
                buf.removeFirst(pos)
                pos = 0
            }
            if buf.count >= 8192 { return nil }
            if eof {
                if buf.isEmpty { return nil }
                let line = buf
                buf = []
                return String(bytes: line, encoding: .utf8)
            }
            var chunk = [UInt8](repeating: 0, count: 4096)
            let n = recv(fd, &chunk, chunk.count, 0)
            if n <= 0 { eof = true; continue }
            buf.append(contentsOf: chunk[0..<n])
        }
    }
}

/// Routes delegate callbacks from the single shared URLSession to the
/// per-connection StreamState registered for each task.
private final class ProxyStreamRouter: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    private let lock = NSLock()
    private var states: [Int: StreamState] = [:]

    func register(task: URLSessionTask, state: StreamState) {
        lock.lock()
        states[task.taskIdentifier] = state
        lock.unlock()
    }

    private func state(for task: URLSessionTask) -> StreamState? {
        lock.lock()
        defer { lock.unlock() }
        return states[task.taskIdentifier]
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        state(for: task)?.urlSession(session, task: task, willPerformHTTPRedirection: response, newRequest: request, completionHandler: completionHandler)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        state(for: dataTask)?.urlSession(session, dataTask: dataTask, didReceive: response, completionHandler: completionHandler)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        state(for: dataTask)?.urlSession(session, dataTask: dataTask, didReceive: data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let st = state(for: task)
        st?.urlSession(session, task: task, didCompleteWithError: error)
        lock.lock()
        states.removeValue(forKey: task.taskIdentifier)
        lock.unlock()
    }
}

private final class StreamState: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    let cond = NSCondition()
    var response: HTTPURLResponse?
    var pendingData: [Data] = []
    var done = false
    var suspended = false
    private weak var currentTask: URLSessionDataTask?
    var bufferedBytes = 0
    private let upstreamHost: String
    private let rangeHeader: String

    init(upstreamHost: String, rangeHeader: String) {
        self.upstreamHost = upstreamHost
        self.rangeHeader = rangeHeader
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        var r = request
        // Always keep the exact User-Agent signed by /direct.
        r.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        if !rangeHeader.isEmpty { r.setValue(rangeHeader, forHTTPHeaderField: "Range") }
        // Only send session cookie back to our own server, never to 115 CDN or other hosts.
        if let h = r.url?.host, h != upstreamHost {
            r.setValue(nil, forHTTPHeaderField: "Cookie")
            r.setValue(nil, forHTTPHeaderField: "Authorization")
        }
        // Carry Range across redirect to 115 CDN if caller provided one.
        completionHandler(r)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        cond.lock()
        self.response = response as? HTTPURLResponse
        cond.signal()
        cond.broadcast()
        cond.unlock()
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        cond.lock()
        currentTask = dataTask
        pendingData.append(data)
        bufferedBytes += data.count
        if bufferedBytes > 8 * 1024 * 1024 && !suspended {
            suspended = true
            dataTask.suspend()
        }
        cond.broadcast()
        cond.unlock()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        cond.lock()
        done = true
        cond.broadcast()
        cond.unlock()
    }

    func resumeTask() {
        cond.lock()
        let t = currentTask
        cond.unlock()
        t?.resume()
    }
}
