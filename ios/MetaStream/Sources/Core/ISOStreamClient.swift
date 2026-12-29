import Foundation

/// Random-access reader for an ISO's virtual M2TS/VOB stream. Metadata comes
/// from MetaStream; every media Range request goes directly to the 115 CDN.
final class ISOStreamClient {
    static let blockSize: Int64 = 2 * 1024 * 1024
    private static let cacheLimit = 12

    private let id: String
    private let planLock = NSLock()
    private let cacheLock = NSLock()
    private var cachedPlan: ISOClientPlan?
    private var blocks: [Int64: Data] = [:]
    private var order: [Int64] = []
    private var prefetching: Set<Int64> = []
    private var invalidated = false

    init(id: String) { self.id = id }

    func invalidate() {
        cacheLock.lock()
        invalidated = true
        blocks.removeAll()
        order.removeAll()
        prefetching.removeAll()
        cacheLock.unlock()
    }

    func currentPlan() throws -> ISOClientPlan {
        planLock.lock()
        let existing = cachedPlan
        planLock.unlock()
        if let existing { return existing }
        let loaded = try fetchPlan(fresh: false)
        planLock.lock()
        cachedPlan = loaded
        planLock.unlock()
        return loaded
    }

    private func refreshPlan() throws {
        let loaded = try fetchPlan(fresh: true)
        planLock.lock()
        cachedPlan = loaded
        planLock.unlock()
    }

    private func fetchPlan(fresh: Bool) throws -> ISOClientPlan {
        let semaphore = DispatchSemaphore(value: 0)
        var result: Result<ISOClientPlan, Error>?
        Task { [id = self.id] in
            do {
                result = .success(try await MetaAPI().isoPlan(id: id, fresh: fresh))
            } catch {
                result = .failure(error)
            }
            semaphore.signal()
        }
        guard semaphore.wait(timeout: .now() + 50) == .success else {
            throw ISOStreamError.message("获取 ISO 播放计划超时")
        }
        guard let result else { throw ISOStreamError.message("获取 ISO 播放计划失败") }
        switch result {
        case .success(let plan):
            guard !plan.url.isEmpty, plan.size > 0, !plan.ranges.isEmpty else {
                throw ISOStreamError.message("ISO 播放计划不完整")
            }
            return plan
        case .failure(let error): throw error
        }
    }

    func read(at position: Int64, maxCount: Int) throws -> Data {
        guard maxCount > 0 else { return Data() }
        cacheLock.lock()
        let closed = invalidated
        cacheLock.unlock()
        if closed { throw ISOStreamError.message("ISO 播放已关闭") }
        let plan = try currentPlan()
        guard position >= 0, position < plan.size else { return Data() }
        var cursor = position
        var out = Data()
        out.reserveCapacity(min(maxCount, 256 * 1024))
        while out.count < maxCount && cursor < plan.size {
            guard let range = rangeAt(plan.ranges, cursor) else {
                throw ISOStreamError.message("ISO 物理分段映射不完整")
            }
            let within = cursor - range.virtualOffset
            var count = min(maxCount - out.count, Int(range.length - within))
            if range.hole {
                out.append(Data(repeating: 0, count: count))
            } else {
                let physical = range.isoOffset + within
                let blockOffset = (physical / Self.blockSize) * Self.blockSize
                let block = try loadBlock(blockOffset, allowRefresh: true)
                let inBlock = Int(physical - blockOffset)
                guard inBlock < block.count else { throw ISOStreamError.message("115 返回的 ISO 块过短") }
                count = min(count, block.count - inBlock)
                let start = block.index(block.startIndex, offsetBy: inBlock)
                let end = block.index(start, offsetBy: count)
                out.append(block[start..<end])
                prefetch(blockOffset + Self.blockSize)
            }
            cursor += Int64(count)
        }
        return out
    }

    private func rangeAt(_ ranges: [ISOPlanRange], _ position: Int64) -> ISOPlanRange? {
        var lo = 0
        var hi = ranges.count - 1
        while lo <= hi {
            let mid = (lo + hi) / 2
            let range = ranges[mid]
            if position < range.virtualOffset {
                hi = mid - 1
            } else if position >= range.virtualOffset + range.length {
                lo = mid + 1
            } else {
                return range
            }
        }
        return nil
    }

    private func cachedBlock(_ offset: Int64) -> Data? {
        cacheLock.lock()
        defer { cacheLock.unlock() }
        guard let data = blocks[offset] else { return nil }
        if let idx = order.firstIndex(of: offset) {
            order.remove(at: idx)
            order.append(offset)
        }
        return data
    }

    private func storeBlock(_ data: Data, offset: Int64) {
        cacheLock.lock()
        if blocks[offset] == nil { order.append(offset) }
        blocks[offset] = data
        while order.count > Self.cacheLimit {
            let old = order.removeFirst()
            blocks.removeValue(forKey: old)
        }
        cacheLock.unlock()
    }

    private func loadBlock(_ offset: Int64, allowRefresh: Bool) throws -> Data {
        if let cached = cachedBlock(offset) { return cached }
        var lastError: Error?
        for _ in 0..<3 {
            if let cached = cachedBlock(offset) { return cached }
            do {
                let plan = try currentPlan()
                let response = try requestBlock(plan: plan, offset: offset)
                if [401, 403, 410].contains(response.status) {
                    guard allowRefresh else { throw ISOStreamError.message("ISO 预读签名已过期") }
                    try refreshPlan()
                    continue
                }
                guard response.status == 206 || (response.status == 200 && offset == 0) else {
                    throw ISOStreamError.message("115 CDN ISO Range HTTP \(response.status)")
                }
                if response.status == 206, !response.contentRange.hasPrefix("bytes \(offset)-") {
                    throw ISOStreamError.message("115 CDN 返回了错误的 ISO Range")
                }
                guard !response.data.isEmpty else { throw ISOStreamError.message("115 返回空 ISO 块") }
                storeBlock(response.data, offset: offset)
                return response.data
            } catch {
                lastError = error
            }
        }
        throw lastError ?? ISOStreamError.message("读取 115 ISO 数据失败")
    }

    private func prefetch(_ offset: Int64) {
        guard let plan = try? currentPlan(), plan.isoSize <= 0 || offset < plan.isoSize else { return }
        cacheLock.lock()
        if invalidated || blocks[offset] != nil || prefetching.contains(offset) {
            cacheLock.unlock()
            return
        }
        prefetching.insert(offset)
        cacheLock.unlock()
        DispatchQueue.global(qos: .utility).async { [weak self] in
            guard let self else { return }
            _ = try? self.loadBlock(offset, allowRefresh: false)
            self.cacheLock.lock()
            self.prefetching.remove(offset)
            self.cacheLock.unlock()
        }
    }

    private func requestBlock(plan: ISOClientPlan, offset: Int64) throws -> RangeResponse {
        guard let url = URL(string: plan.url) else { throw ISOStreamError.message("115 ISO 地址无效") }
        var request = URLRequest(url: url, timeoutInterval: 95)
        request.setValue(plan.userAgent.isEmpty ? Fmt.userAgent : plan.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request.setValue("bytes=\(offset)-\(offset + Self.blockSize - 1)", forHTTPHeaderField: "Range")

        let delegate = RangeRequestDelegate(offset: offset, limit: Int(Self.blockSize))
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 95
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: queue)
        defer { session.invalidateAndCancel() }
        let task = session.dataTask(with: request)
        task.resume()
        guard delegate.semaphore.wait(timeout: .now() + 100) == .success else {
            task.cancel()
            throw ISOStreamError.message("读取 115 ISO 块超时")
        }
        if let error = delegate.error { throw error }
        guard let response = delegate.response else { throw ISOStreamError.message("115 ISO 响应异常") }
        return RangeResponse(status: response.statusCode,
                             contentRange: response.value(forHTTPHeaderField: "Content-Range") ?? "",
                             data: delegate.data)
    }
}

private struct RangeResponse {
    let status: Int
    let contentRange: String
    let data: Data
}

private enum ISOStreamError: LocalizedError {
    case message(String)
    var errorDescription: String? {
        switch self { case .message(let text): return text }
    }
}

/// Serial URLSession delegate with a hard memory ceiling. If a broken endpoint
/// ignores Range and starts returning the whole ISO, only the first block is
/// retained and the transfer is cancelled immediately.
private final class RangeRequestDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    let semaphore = DispatchSemaphore(value: 0)
    let offset: Int64
    let limit: Int
    var response: HTTPURLResponse?
    var data = Data()
    var error: Error?
    private var limitReached = false
    private var responseRejected = false

    init(offset: Int64, limit: Int) {
        self.offset = offset
        self.limit = limit
        data.reserveCapacity(min(limit, 256 * 1024))
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let http = response as? HTTPURLResponse
        self.response = http
        guard let code = http?.statusCode, code == 206 || (code == 200 && offset == 0) else {
            responseRejected = true
            completionHandler(.cancel)
            return
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
        if data.count + chunk.count > limit {
            let remaining = max(0, limit - data.count)
            if remaining > 0 { data.append(chunk.prefix(remaining)) }
            limitReached = true
            dataTask.cancel()
            return
        }
        data.append(chunk)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if !limitReached && !responseRejected, self.error == nil { self.error = error }
        semaphore.signal()
    }
}
