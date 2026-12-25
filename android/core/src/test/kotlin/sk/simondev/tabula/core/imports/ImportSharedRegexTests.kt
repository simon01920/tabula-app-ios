package sk.simondev.tabula.core.imports

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.shouldBe

/** The import regexes are built once and shared: matching from many threads at once gives the same results as one thread. */
class ImportSharedRegexTests {
    private val samples = listOf(
        "MAT 204 (A)", "A: FYZ\nNovák", "(B) ANJ 3P1", "MAT (A) / FYZ (B)", "Ján Novák", "SJL [cv] C1.04", "12.", "B-204",
        "Dejepis\nJ. Kováč\n2O4", "1. hod\n8:00-8:45", "1:00–1:50 p.m.", "第3节\n10:00-10:45", "2\n8h55-9h50", "12:30–1:15", "Period 4\n10:55",
    )

    /** Every regex-backed entry point over [samples]. */
    private fun fingerprint() = samples.map { text ->
        listOf(
            ImportCellSplitter.split(text, ImportParserOptions(), listOf("sk", "en")), ImportBellInference.header(text),
            ImportBellInference.times(text), ImportBellInference.isHeaderLike(text), ImportCellSplitter.isRoomToken(text),
        )
    }

    @Test fun concurrentMatchingEqualsSerial() {
        val serial = fingerprint()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = pool.invokeAll(List(16) { Callable { fingerprint() } }).map { it.get() }
            results shouldBe List(16) { serial }
        } finally {
            pool.shutdown()
        }
        fingerprint() shouldBe serial
    }
}
