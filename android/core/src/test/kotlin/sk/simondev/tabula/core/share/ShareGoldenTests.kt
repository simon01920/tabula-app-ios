package sk.simondev.tabula.core.share

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden

class ShareGoldenTests {
    @Test fun envelopesAndPayloadsEqualSwift() {
        val out = File("build/share-out").also { it.mkdirs() } // for `tools/golden/run.sh verify`
        for (name in Golden.scenarios) {
            val db = Golden.database(name)
            val (envelope, warnings) = ShareExport.encode(db, db.timetables[0].id, includeTasks = true)
            File(out, "$name.share.txt").writeText(envelope.text)
            val payload = ShareExport.makePayload(db, db.timetables[0].id, includeTasks = true).payload
            assertEquals(Golden.text("$name.share.json"), String(ShareCodec.canonicalJSON(payload)), name)
            assertEquals(payload, ShareCodec.decode(Golden.text("$name.share.txt")), name)
            assertEquals(Golden.text("$name.share.txt"), envelope.text, name)
            assertEquals(emptyList<ShareWarning>(), warnings)
            assertEquals(
                Golden.sections("$name.results.json")["share"],
                listOf(Golden.line("V", envelope.jsonByteCount, envelope.compressedByteCount, envelope.route, "")),
            )
        }
    }
}
