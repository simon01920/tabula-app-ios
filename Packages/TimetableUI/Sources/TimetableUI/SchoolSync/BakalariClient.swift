// The Bakaláři transport rules (SCHOOL_SYNC_BAKALARI §4, §5a), pure so they are tested on Linux with fake answers. The app's
// `BakalariWire` only sends one `BakalariRequest` as a GET (it cannot be given a free address), in an ephemeral session without
// cookies or cache that follows no redirect and stops receiving at `request.maxBytes`. Everything else is decided here:
// - a request goes out only when the school (or the finder) `owns` its address (S2);
// - a redirect is followed only when the core's `outcome` says `.redirect`, through `BakalariRequest.following`, at most twice (S3);
// - TLS failures are `.certificate`, a name that resolves to a local address is `.invalidAddress`, time-outs `.unreachable`;
// - one request at a time: callers await each one (the sync runs one operation at a time).
// Nothing here logs; errors carry no data.
import Foundation
import TimetableCore

/// What the wire got back. The body only of a 2xx answer; printing shows neither it nor the address.
public struct BakalariAnswer: Sendable, CustomStringConvertible {
    public var status: Int
    public var location: String?
    public var body: Data

    public init(status: Int, location: String? = nil, body: Data = Data()) {
        self.status = status
        self.location = location
        self.body = body
    }

    public var description: String { "BakalariAnswer(\(status), \(body.count) bytes)" }
}

/// Sends exactly the GET of `request` (its URL and headers, nothing added but the system's own) and receives at most
/// `request.maxBytes`. Throws `URLError` (`.dataLengthExceedsMaximum`, `.cancelled`, TLS codes …) or `BakalariLocalAddress`.
public protocol BakalariWire: Sendable {
    func send(_ request: BakalariRequest) async throws -> BakalariAnswer
}

/// The school's name resolves to a private, loopback or link-local address: nothing was sent (spec §5a).
public struct BakalariLocalAddress: Error, Sendable {
    public init() {}
}

public enum BakalariClient {
    /// The body of the answer to `request`, after at most two allowed redirects. Throws `BakalariError` or `CancellationError`.
    public static func send(_ request: BakalariRequest, wire: any BakalariWire) async throws -> Data {
        var current = request
        for hop in 0...2 {
            // S2: also for the first address (the builders cannot leave the school, but the check costs nothing).
            guard current.school?.owns(current.url) ?? BakalariFinder.owns(current.url) else { throw BakalariError.invalidAddress }
            let answer: BakalariAnswer
            do {
                answer = try await wire.send(current)
            } catch let error as URLError {
                throw try failure(error)
            } catch is CancellationError {
                throw CancellationError()
            } catch is BakalariLocalAddress {
                throw BakalariError.invalidAddress
            } catch {
                throw BakalariError.unreachable
            }
            guard answer.body.count <= current.maxBytes else { throw BakalariError.tooLarge }
            switch current.outcome(status: answer.status, location: answer.location) {
            case .answer: return answer.body
            case .failure(let error): throw error
            case .redirect(let target):
                guard hop < 2, let next = current.following(target) else { throw BakalariError.unreadable }
                current = next
            }
        }
        throw BakalariError.unreadable
    }

    /// A transport error: cancelled stays a cancellation; any TLS refusal is `.certificate` (trust is never weakened).
    static func failure(_ error: URLError) throws -> BakalariError {
        switch error.code {
        case .cancelled: throw CancellationError()
        case .dataLengthExceedsMaximum: return .tooLarge
        case .serverCertificateHasBadDate, .serverCertificateUntrusted, .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid,
             .clientCertificateRejected, .clientCertificateRequired, .secureConnectionFailed: return .certificate
        case .appTransportSecurityRequiresSecureConnection: return .notSecure
        default: return .unreachable
        }
    }

    /// The wire may send only when the host's lookup found addresses and every one is public. A failed, timed-out or empty lookup
    /// (`nil` or `[]`) sends nothing: the wire reports it as `URLError(.cannotFindHost)`, read as `unreachable` (spec §5a).
    public static func mayConnect(resolved: [[UInt8]]?) -> Bool {
        guard let resolved, !resolved.isEmpty else { return false }
        return resolved.allSatisfy(isPublicAddress)
    }

    /// `false` for an address the phone must never talk to for a school: unspecified, loopback, private, carrier-grade NAT,
    /// link-local, multicast or reserved IPv4; IPv6 loopback, link-local, site-local, unique-local and multicast, and IPv4 inside
    /// IPv6 (mapped, compatible, NAT64 `64:ff9b::/96`) by the IPv4 rule. `bytes`: 4 (IPv4) or 16 (IPv6) in network order.
    public static func isPublicAddress(_ bytes: [UInt8]) -> Bool {
        switch bytes.count {
        case 4:
            let (a, b) = (bytes[0], bytes[1])
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && (16...31).contains(b))
                     || (a == 192 && b == 168) || (a == 100 && (64...127).contains(b)))
        case 16:
            let v4 = Array(bytes[12...])
            if bytes[0..<10].allSatisfy({ $0 == 0 }) && ((bytes[10] == 0xff && bytes[11] == 0xff) || (bytes[10] == 0 && bytes[11] == 0)) {
                return isPublicAddress(v4)   // ::ffff:a.b.c.d, ::a.b.c.d, and :: / ::1 (0.0.0.x)
            }
            if Array(bytes[0..<12]) == [0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0] { return isPublicAddress(v4) }
            let (a, b) = (bytes[0], bytes[1])
            return !(a == 0xff || (a & 0xfe) == 0xfc || (a == 0xfe && (b & 0xc0) == 0x80) || (a == 0xfe && (b & 0xc0) == 0xc0))
        default:
            return false
        }
    }
}
