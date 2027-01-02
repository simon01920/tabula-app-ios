// The one GET behind the Bakaláři, ПС-Розклад and Optivum wires (SCHOOL_SYNC_BAKALARI §4a, SCHOOL_SYNC_ROZKLAD §4a,
// SCHOOL_SYNC_OPTIVUM §4a), moved here from the Bakaláři wire so the resolver exists once. Only `BakalariURLSessionWire`,
// `RozkladURLSessionWire` and `OptivumURLSessionWire` call it (validate S4), each with the URL and headers of a request its core
// built; nothing else reaches it.
// Its own ephemeral session (`URLSessionConfiguration.tabula`: no cookie store, no cache, no cookies sent, `User-Agent: Tabula`,
// no other identifier), a request stops after 15 s without data and after 30 s in all, the system's normal certificate checks (no
// trust code, no pinning; a TLS refusal arrives as a `URLError` the clients map to `.certificate`), receiving stopped at
// `maxBytes`, and no redirect followed by the system: the 3xx itself goes back to the client, which decides. Never logs.
// Resolved addresses: before sending, the host is resolved with getaddrinfo(3), at most 5 s. A failed, timed-out or empty
// lookup sends nothing (`URLError(.cannotFindHost)` → unreachable); an address `PublicAddress.isPublic` refuses refuses the
// request (`LocalAddressRefused`). Cancel and the 5 s limit end the wait at once; a lookup still blocked in the system goes on on
// its own queue and holds nothing (no operation, no next step). Not covered: URLSession resolves the name again itself, so a name
// that answers differently a moment later (DNS rebinding) is not caught here; TLS still refuses such a server unless it holds a
// valid certificate for that public name. A system proxy or VPN resolves on its side.
// APIs (developer.apple.com, checked 2027-01-02): URLSession.bytes(for:delegate:) (iOS 15), URLSessionTaskDelegate.
//   urlSession(_:task:willPerformHTTPRedirection:newRequest:) async -> URLRequest? (`nil` = do not follow); getaddrinfo(3)/
//   freeaddrinfo(3) (Darwin libc). One request at a time: every caller awaits each request and each sync runs one operation at a
//   time. URLSessionTaskTransactionMetrics.remoteAddress (iOS 13) was considered: the docs do not say when its callback comes
//   relative to the answer, so it is not relied on.
import Foundation
import TimetableUI

enum PublicHTTPSGet {
    private static let session = URLSession(configuration: .tabula(timeout: 15))

    /// Status, `Location` and the body (only of a 2xx answer, at most `maxBytes`). Throws `URLError` or `LocalAddressRefused`.
    static func send(_ url: URL, headers: [String: String], maxBytes: Int) async throws -> (status: Int, location: String?, body: Data) {
        guard url.scheme == "https", let host = url.host else { throw URLError(.unsupportedURL) }
        let resolved = await lookUp(host)
        try Task.checkCancellation()
        guard let resolved, !resolved.isEmpty else { throw URLError(.cannotFindHost) }
        guard PublicAddress.mayConnect(resolved: resolved) else { throw LocalAddressRefused() }
        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "GET"
        urlRequest.httpShouldHandleCookies = false
        for (name, value) in headers { urlRequest.setValue(value, forHTTPHeaderField: name) }
        let (bytes, response) = try await session.bytes(for: urlRequest, delegate: NoRedirects())
        defer { bytes.task.cancel() }   // leaving early stops the transfer
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard response.expectedContentLength <= Int64(maxBytes) else { throw URLError(.dataLengthExceedsMaximum) }
        var body = Data()
        if (200..<300).contains(http.statusCode) {
            for try await byte in bytes {
                guard body.count < maxBytes else { throw URLError(.dataLengthExceedsMaximum) }
                body.append(byte)
            }
        }
        return (http.statusCode, http.value(forHTTPHeaderField: "Location"), body)
    }

    /// The addresses of `host`, or `nil` when the lookup failed, took over 5 s or was cancelled. getaddrinfo blocks, so it runs on
    /// its own queue; the wait ends at the first of: the answer, the time limit, Cancel.
    static func lookUp(_ host: String) async -> [[UInt8]]? {
        let once = Once()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                once.start(continuation)
                DispatchQueue.global(qos: .userInitiated).async { once.finish(addresses(of: host)) }
                DispatchQueue.global().asyncAfter(deadline: .now() + 5) { once.finish(nil) }
            }
        } onCancel: {
            once.finish(nil)
        }
    }

    /// Resumes the wait exactly once, also when Cancel came before the wait began.
    private final class Once: @unchecked Sendable {
        // @unchecked: every access is under `lock`.
        private let lock = NSLock()
        private var continuation: CheckedContinuation<[[UInt8]]?, Never>?
        private var result: [[UInt8]]??

        func start(_ continuation: CheckedContinuation<[[UInt8]]?, Never>) {
            lock.lock()
            if let result {
                lock.unlock()
                continuation.resume(returning: result)
            } else {
                self.continuation = continuation
                lock.unlock()
            }
        }

        func finish(_ value: [[UInt8]]?) {
            lock.lock()
            guard result == nil else { lock.unlock(); return }
            result = .some(value)
            let waiting = continuation
            continuation = nil
            lock.unlock()
            waiting?.resume(returning: value)
        }
    }

    private static func addresses(of host: String) -> [[UInt8]]? {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM
        var list: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, nil, &hints, &list) == 0, let first = list else { return nil }
        defer { freeaddrinfo(first) }
        var found: [[UInt8]] = []
        var node: UnsafeMutablePointer<addrinfo>? = first
        while let current = node {
            if let address = current.pointee.ai_addr {
                switch Int32(address.pointee.sa_family) {
                case AF_INET:
                    let raw = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
                    found.append(withUnsafeBytes(of: raw) { Array($0) })
                case AF_INET6:
                    let raw = address.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { $0.pointee.sin6_addr }
                    found.append(withUnsafeBytes(of: raw) { Array($0) })
                default:
                    found.append([])   // an unknown family is never public
                }
            }
            node = current.pointee.ai_next
        }
        return found
    }
}

/// Every redirect comes back as the 3xx answer (S3).
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        nil
    }
}
