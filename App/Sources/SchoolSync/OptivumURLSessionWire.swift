// The Optivum wire (SCHOOL_SYNC_OPTIVUM §4, §4a, §5a): sends the GET of one `OptivumRequest` (it has no way to take a free
// address) and nothing else, through the shared `PublicHTTPSGet` (ephemeral session, 15 s / 30 s, system TLS, no cookies, cache or
// identifier, the 5 s host lookup that refuses local addresses, receiving stopped at `request.maxBytes`, no redirect followed by
// the system: the 3xx goes back to `OptivumClient`, which follows only what the core's `outcome` allows, at most twice). Never logs.
import Foundation
import TimetableCore
import TimetableUI

struct OptivumURLSessionWire: OptivumWire {
    func send(_ request: OptivumRequest) async throws -> OptivumReply {
        let answer = try await PublicHTTPSGet.send(request.url, headers: request.headers, maxBytes: request.maxBytes)
        return OptivumReply(status: answer.status, location: answer.location, body: answer.body)
    }
}
