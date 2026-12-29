// One GET over HTTPS for the holiday lookup and calendar links (STUDENT_TOOLS.md §1, §4). Same session style as
// `ShareServiceClient` (ephemeral: no cookies, cache or credentials). Links can be private: nothing here logs a URL.
// APIs (docs JSON checked 2026-12-28): URLSession.bytes(for:delegate:) (iOS 15), URLSessionTaskDelegate
//   urlSession(_:task:willPerformHTTPRedirection:newRequest:) async -> URLRequest? (`nil` = do not follow).
import Foundation

enum HTTPSFetch {
    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        configuration.waitsForConnectivity = false
        return URLSession(configuration: configuration)
    }()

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

/// Follows a redirect only to another HTTPS address; otherwise the 3xx answer itself arrives and is refused.
private final class HTTPSRedirectsOnly: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        request.url?.scheme?.lowercased() == "https" ? request : nil
    }
}
