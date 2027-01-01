// The EduPage wire (SCHOOL_SYNC §5, SECURITY_REQUIREMENTS S1, S3, S5, S6): sends the bytes `EduPageClient` gives it and nothing
// else. Its own ephemeral session (`URLSessionConfiguration.tabula`: no cookie store, no cache, `User-Agent: Tabula`), 15 s per
// request and 30 s in all, the system's normal certificate checks (no trust code, no pinning), a body stopped at `maxBytes`, and
// no redirect followed by the system: the 3xx itself goes back to the client, which decides (S3). Never logs.
// APIs (developer.apple.com, checked 2026-12-28 for HTTPSFetch and again 2027-01-01): URLSession.bytes(for:delegate:) (iOS 15),
//   URLSessionTaskDelegate.urlSession(_:task:willPerformHTTPRedirection:newRequest:) async -> URLRequest? (`nil` = do not
//   follow; the redirect response is delivered), HTTPURLResponse.allHeaderFields / value(forHTTPHeaderField:),
//   HTTPCookie.cookies(withResponseHeaderFields:for:).
import Foundation
import TimetableCore
import TimetableUI

struct EduPageURLSessionWire: EduPageWire {
    private static let session = URLSession(configuration: .tabula(timeout: 15))

    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        guard request.url.scheme == "https" else { throw URLError(.unsupportedURL) }
        var urlRequest = URLRequest(url: request.url)
        urlRequest.httpMethod = request.method
        urlRequest.httpBody = request.body
        for (name, value) in request.headers { urlRequest.setValue(value, forHTTPHeaderField: name) }
        let (bytes, response) = try await Self.session.bytes(for: urlRequest, delegate: NoRedirects())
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
        var fields: [String: String] = [:]
        for case let (name as String, value as String) in http.allHeaderFields { fields[name] = value }
        // HTTPCookie refuses cookies for other domains; the client keeps the rest in memory and sends them only to this school.
        let cookies = HTTPCookie.cookies(withResponseHeaderFields: fields, for: request.url)
        return EduPageAnswer(status: http.statusCode, location: http.value(forHTTPHeaderField: "Location"),
                             cookies: Dictionary(cookies.map { ($0.name, EduPageSecret($0.value)) }, uniquingKeysWith: { _, last in last }),
                             headers: fields.filter { $0.key.caseInsensitiveCompare("Set-Cookie") != .orderedSame }, body: body)
    }
}

/// Every redirect comes back as the 3xx answer (S3).
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        nil
    }
}
