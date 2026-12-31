// One GET over HTTPS for the holiday lookup and calendar links (STUDENT_TOOLS.md §1, §4). Same session as
// `ShareServiceClient` (`URLSessionConfiguration.tabula`). Links can be private: nothing here logs a URL.
// APIs (docs JSON checked 2026-12-28): URLSession.bytes(for:delegate:) (iOS 15), URLSessionTaskDelegate
//   urlSession(_:task:willPerformHTTPRedirection:newRequest:) async -> URLRequest? (`nil` = do not follow).
import Foundation

enum HTTPSFetch {
    private static let session = URLSession(configuration: .tabula(timeout: 15))

    /// The body of a 200 answer of at most `maxBytes`; `.dataLengthExceedsMaximum` when it is larger.
    @concurrent
    static func data(from url: URL, maxBytes: Int) async throws(URLError) -> Data {
        guard url.scheme?.lowercased() == "https" else { throw URLError(.unsupportedURL) }
        do {
            let (bytes, response) = try await session.bytes(for: URLRequest(url: url), delegate: HTTPSRedirectsOnly())
            // Leaving early drops `bytes`, so stop its transfer here.
            defer { bytes.task.cancel() }
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            guard response.expectedContentLength <= Int64(maxBytes) else { throw URLError(.dataLengthExceedsMaximum) }
            var data = Data()
            for try await byte in bytes {
                guard data.count < maxBytes else { throw URLError(.dataLengthExceedsMaximum) }
                data.append(byte)
            }
            return data
        } catch let error as URLError {
            throw error
        } catch {
            throw URLError(error is CancellationError ? .cancelled : .unknown)
        }
    }
}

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

/// Follows a redirect only to another HTTPS address; otherwise the 3xx answer itself arrives and is refused.
private final class HTTPSRedirectsOnly: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        request.url?.scheme?.lowercased() == "https" ? request : nil
    }
}
