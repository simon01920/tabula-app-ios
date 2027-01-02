// The Bakaláři wire (SCHOOL_SYNC_BAKALARI §4, §5a): sends the GET of one `BakalariRequest` (it has no way to take a free address)
// and nothing else, through the shared `PublicHTTPSGet` (ephemeral session, 15 s / 30 s, system TLS, the 5 s host lookup that
// refuses local addresses, receiving stopped at `request.maxBytes`, no redirect followed by the system: the 3xx goes back to
// `BakalariClient`, which decides). Never logs.
import Foundation
import TimetableCore
import TimetableUI

struct BakalariURLSessionWire: BakalariWire {
    func send(_ request: BakalariRequest) async throws -> BakalariAnswer {
        let answer = try await PublicHTTPSGet.send(request.url, headers: request.headers, maxBytes: request.maxBytes)
        return BakalariAnswer(status: answer.status, location: answer.location, body: answer.body)
    }
}
