// The ПС-Розклад wire (SCHOOL_SYNC_ROZKLAD §4, §4a, §5a): sends the GET of one `RozkladRequest` (it has no way to take a free
// address) and nothing else, through the shared `PublicHTTPSGet` (ephemeral session, 15 s / 30 s, system TLS, the 5 s host lookup
// that refuses local addresses, receiving stopped at `RozkladAnswer.maxBytes`, no redirect followed by the system: the 3xx goes
// back to `RozkladClient`, which follows only what the core's `outcome` allows, at most twice). Never logs.
import Foundation
import TimetableCore
import TimetableUI

struct RozkladURLSessionWire: RozkladWire {
    func send(_ request: RozkladRequest) async throws -> RozkladReply {
        let answer = try await PublicHTTPSGet.send(request.url, headers: request.headers, maxBytes: RozkladAnswer.maxBytes)
        return RozkladReply(status: answer.status, location: answer.location, body: answer.body)
    }
}
