// Which resolved addresses a school wire may talk to (SCHOOL_SYNC_BAKALARI §4a, SCHOOL_SYNC_ROZKLAD §4a): the decision part of
// the host lookup that the Bakaláři and ПС-Розклад wires share (the lookup itself is the app's `PublicHTTPSGet`). Pure, tested.
import Foundation

/// The host resolves to a private, loopback or link-local address (or another the phone must not reach): nothing was sent.
public struct LocalAddressRefused: Error, Sendable {
    public init() {}
}

public typealias BakalariLocalAddress = LocalAddressRefused

public enum PublicAddress {
    /// The wire may send only when the host's lookup found addresses and every one is public. A failed, timed-out or empty lookup
    /// (`nil` or `[]`) sends nothing: the wire reports it as `URLError(.cannotFindHost)`, read as `unreachable`.
    public static func mayConnect(resolved: [[UInt8]]?) -> Bool {
        guard let resolved, !resolved.isEmpty else { return false }
        return resolved.allSatisfy(isPublic)
    }

    /// `false` for an address the phone must never talk to for a school: unspecified, loopback, private, carrier-grade NAT,
    /// IETF protocol assignments (192.0.0.0/24), link-local, multicast or reserved IPv4; IPv6 loopback, link-local, site-local,
    /// unique-local, multicast and local-use NAT64 (64:ff9b:1::/48), and IPv4 inside IPv6 (mapped, compatible, NAT64
    /// `64:ff9b::/96`) by the IPv4 rule. `bytes`: 4 (IPv4) or 16 (IPv6) in network order.
    public static func isPublic(_ bytes: [UInt8]) -> Bool {
        switch bytes.count {
        case 4:
            let (a, b, c) = (bytes[0], bytes[1], bytes[2])
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && (16...31).contains(b))
                     || (a == 192 && b == 168) || (a == 100 && (64...127).contains(b)) || (a == 192 && b == 0 && c == 0))
        case 16:
            let v4 = Array(bytes[12...])
            if bytes[0..<10].allSatisfy({ $0 == 0 }) && ((bytes[10] == 0xff && bytes[11] == 0xff) || (bytes[10] == 0 && bytes[11] == 0)) {
                return isPublic(v4)   // ::ffff:a.b.c.d, ::a.b.c.d, and :: / ::1 (0.0.0.x)
            }
            if Array(bytes[0..<12]) == [0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0] { return isPublic(v4) }
            if Array(bytes[0..<6]) == [0x00, 0x64, 0xff, 0x9b, 0x00, 0x01] { return false }   // local-use NAT64 (RFC 8215)
            let (a, b) = (bytes[0], bytes[1])
            return !(a == 0xff || (a & 0xfe) == 0xfc || (a == 0xfe && (b & 0xc0) == 0x80) || (a == 0xfe && (b & 0xc0) == 0xc0))
        default:
            return false
        }
    }
}
