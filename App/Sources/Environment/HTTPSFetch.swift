// One GET over HTTPS for the holiday lookup and calendar links (STUDENT_TOOLS.md §1, §4; CALENDAR_LINKS.md §3). Same session
// as `URLSessionConfiguration.tabula` below (no cookie store, no cache, `User-Agent: Tabula`; SECURITY_REQUIREMENTS S6).
// Links can be private: nothing here logs a URL.
// APIs (docs JSON checked 2026-12-28): URLSession.bytes(for:delegate:) (iOS 15), URLSessionTaskDelegate
//   urlSession(_:task:willPerformHTTPRedirection:newRequest:) async -> URLRequest? (`nil` = do not follow),
//   URLSessionConfiguration.httpCookieStorage / httpShouldSetCookies / urlCache, HTTPURLResponse.value(forHTTPHeaderField:).
import Foundation

enum HTTPSFetch {
    private static let session = URLSession(configuration: .tabula(timeout: 15))

    /// A conditional answer: `status` 200 with `data`, or another status with no body read.
    struct Answer: Sendable {
        let status: Int
        let data: Data
        let etag: String?
        let lastModified: String?
    }

    /// The body of a 200 answer of at most `maxBytes`; `.dataLengthExceedsMaximum` when it is larger.
    @concurrent
    static func data(from url: URL, maxBytes: Int) async throws(URLError) -> Data {
        let answer = try await get(url, maxBytes: maxBytes)
        guard answer.status == 200 else { throw URLError(.badServerResponse) }
        return answer.data
    }

    /// A GET with `If-None-Match` / `If-Modified-Since` when given. Only a 200 body is read (at most `maxBytes`).
    @concurrent
    static func get(_ url: URL, etag: String? = nil, lastModified: String? = nil, maxBytes: Int) async throws(URLError) -> Answer {
        guard url.scheme?.lowercased() == "https" else { throw URLError(.unsupportedURL) }
        var request = URLRequest(url: url)
        if let etag { request.setValue(etag, forHTTPHeaderField: "If-None-Match") }
        if let lastModified { request.setValue(lastModified, forHTTPHeaderField: "If-Modified-Since") }
        do {
            let (bytes, response) = try await session.bytes(for: request, delegate: HTTPSRedirectsOnly())
            // Leaving early drops `bytes`, so stop its transfer here.
            defer { bytes.task.cancel() }
            guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
            guard http.statusCode == 200 else { return Answer(status: http.statusCode, data: Data(), etag: nil, lastModified: nil) }
            guard response.expectedContentLength <= Int64(maxBytes) else { throw URLError(.dataLengthExceedsMaximum) }
            var data = Data()
            for try await byte in bytes {
                guard data.count < maxBytes else { throw URLError(.dataLengthExceedsMaximum) }
                data.append(byte)
            }
            return Answer(status: 200, data: data, etag: http.value(forHTTPHeaderField: "ETag"),
                          lastModified: http.value(forHTTPHeaderField: "Last-Modified"))
        } catch let error as URLError {
            throw error
        } catch {
            throw URLError(error is CancellationError ? .cancelled : .unknown)
        }
    }
}

// Same name and shape as on feature/privacy, so the two branches merge into one definition.
extension URLSessionConfiguration {
    /// Every Tabula request (DATA_MAP G15, SECURITY_REQUIREMENTS S6): ephemeral, no cookies kept or sent even within the
    /// session, no cache, and `User-Agent: Tabula` instead of the default that names the iOS and CFNetwork versions.
    static func tabula(timeout: TimeInterval) -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.urlCache = nil
        configuration.httpAdditionalHeaders = ["User-Agent": "Tabula"]
        configuration.timeoutIntervalForRequest = timeout
        configuration.timeoutIntervalForResource = timeout * 2
        configuration.waitsForConnectivity = false
        return configuration
    }
}

/// Follows a redirect only to another HTTPS address (any host: no credential, cookie or token is ever sent, and universities
/// move their feeds between hosts; CALENDAR_LINKS §3, exception to S3); otherwise the 3xx answer itself arrives and is refused.
private final class HTTPSRedirectsOnly: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        request.url?.scheme?.lowercased() == "https" ? request : nil
    }
}
