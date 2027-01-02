// The Optivum transport rules (SCHOOL_SYNC_OPTIVUM §4, §4a, §5a), pure so they are tested on Linux with fake answers. The app's
// `OptivumWire` only sends one `OptivumRequest` as a GET (it cannot be given a free address), through the shared `PublicHTTPSGet`:
// ephemeral session without cookies or cache, no redirect followed by the system, receiving stopped at `request.maxBytes`, the
// host resolved first and local addresses refused (`PublicAddress`). Everything else is decided here:
// - a request goes out only when the plan's folder `owns` its address (S2);
// - a redirect is followed only when the core's `outcome` says `.redirect`, through `OptivumRequest.following`, at most twice (S3);
// - TLS failures are `.certificate`, a name that resolves to a local address is `.invalidAddress`, time-outs `.unreachable`;
// - one request at a time: callers await each one (the sync runs one operation at a time).
// Nothing here logs; errors carry no data.
import Foundation
import TimetableCore

/// What the wire got back. The body only of a 2xx answer; printing shows neither it nor the address.
public struct OptivumReply: Sendable, CustomStringConvertible {
    public var status: Int
    public var location: String?
    public var body: Data

    public init(status: Int, location: String? = nil, body: Data = Data()) {
        self.status = status
        self.location = location
        self.body = body
    }

    public var description: String { "OptivumReply(\(status), \(body.count) bytes)" }
}

/// Sends exactly the GET of `request` (its URL and headers, nothing added but the system's own) and receives at most
/// `request.maxBytes`. Throws `URLError` (`.dataLengthExceedsMaximum`, `.cancelled`, TLS codes …) or `LocalAddressRefused`.
public protocol OptivumWire: Sendable {
    func send(_ request: OptivumRequest) async throws -> OptivumReply
}

public enum OptivumClient {
    /// The body of the answer to `request`, after at most two allowed redirects. Throws `OptivumError` or `CancellationError`.
    public static func send(_ request: OptivumRequest, wire: any OptivumWire) async throws -> Data {
        var current = request
        for hop in 0...2 {
            guard current.school.owns(current.url) else { throw OptivumError.invalidAddress }   // S2, also the first address
            let reply: OptivumReply
            do {
                reply = try await wire.send(current)
            } catch let error as URLError {
                // The same codes as Bakaláři (TLS = certificate, size = tooLarge, cancel stays a cancellation).
                throw OptivumError(rawValue: try BakalariClient.failure(error).rawValue) ?? .unreachable
            } catch is CancellationError {
                throw CancellationError()
            } catch is LocalAddressRefused {
                throw OptivumError.invalidAddress
            } catch {
                throw OptivumError.unreachable
            }
            guard reply.body.count <= current.maxBytes else { throw OptivumError.tooLarge }
            switch current.outcome(status: reply.status, location: reply.location) {
            case .answer: return reply.body
            case .failure(let error): throw error
            case .redirect(let target):
                guard hop < 2, let next = current.following(target) else { throw OptivumError.unreadable }
                current = next
            }
        }
        throw OptivumError.unreadable
    }
}
