package sk.simondev.tabula.logic.attachments

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.entitlements.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

private fun ref(id: EntityID<AttachmentRef>, deleted: Boolean = false, sortIndex: Int = 0) =
    AttachmentRef(id, EditorEntities.placeholderMeta.copy(isDeleted = deleted), AttachmentKind.file, fileName = "a.txt", sortIndex = sortIndex)
private fun withTasks(vararg tasks: TaskItem) = SampleScenarios.blank().copy(tasks = tasks.toList())
private fun task(vararg refs: AttachmentRef, deleted: Boolean = false) =
    TaskItem(newID(), EditorEntities.placeholderMeta.copy(isDeleted = deleted), "T", attachments = refs.toList())

class AttachmentFileNameTests {
    private fun clean(raw: String, fallback: String? = null) = AttachmentFileName.sanitize(raw, fallback)

    @Test fun namesAreReducedToOneSafeComponent() {
        val expected = mapOf(
            "../../etc/passwd" to "passwd", "..\\..\\Windows\\win.ini" to "win.ini", ".." to "attachment", "." to "attachment", "../" to "attachment",
            "/" to "attachment", "a/../../b.pdf" to "b.pdf", "" to "attachment", "   " to "attachment", ".pdf" to "pdf", "..pdf.pdf" to "pdf.pdf",
            ".hidden.txt" to "hidden.txt", "a:b*c?d\"e<f>g|h.txt" to "a_b_c_d_e_f_g_h.txt", "line\nbreak\u0000.txt" to "line_break_.txt",
            "photo\u202Egpj.exe" to "photo_gpj.exe", "  report  .pdf  " to "report.pdf",
        )
        expected.forEach { (raw, name) -> clean(raw) shouldBe name }
        clean("", "m4a") shouldBe "attachment.m4a"
        clean("notes", "txt") shouldBe "notes.txt"
        clean("notes.md", "txt") shouldBe "notes.md"
        clean("x", "../evil") shouldBe "x"
    }

    @Test fun unicodeIsKeptAndNormalisedToNFC() {
        clean("Pri\u0301klad u\u0301lohy.pdf") shouldBe "Príklad úlohy.pdf"
        clean("数学の宿題.jpg") shouldBe "数学の宿題.jpg"
        clean("👩‍🎓 notes.txt") shouldBe "👩‍🎓 notes.txt"
    }

    @Test fun lengthIsCappedOnCharacterBoundariesKeepingTheExtension() {
        for ((character, extension) in listOf("é" to ".docx", "👩‍🎓" to ".png")) {
            val name = clean(character.repeat(300) + extension)
            expect(name.toByteArray().size <= AttachmentFileName.maxUTF8Length && name.endsWith(extension), name)
            name.removeSuffix(extension).replace(character, "") shouldBe ""
        }
        AttachmentFileName.pathExtension(clean("a.verylongextension")) shouldBe null
        AttachmentFileName.pathExtension("Board.JPG") shouldBe "jpg"
    }

    @Test fun sanitizeIsIdempotentAndDefinesSafeStoredNames() {
        for (raw in listOf("../../x.pdf", "a:b.txt", "", "Pri\u0301klad.pdf", "x".repeat(400) + ".jpg", ".hidden", "photo\u202Egpj.exe", "ok.JPG", "x".repeat(119) + " y")) {
            val once = clean(raw)
            clean(once) shouldBe once
            expect(AttachmentFileName.isSafeStoredName(once), raw)
        }
        for (bad in listOf("../x", "a/b", "..", "")) expect(!AttachmentFileName.isSafeStoredName(bad), bad)
    }

    @Test fun generatedNamesUseTheGivenZone() {
        val at = Instant.ofEpochSecond(1_791_615_600) // 07:00 UTC = 09:00 CEST
        AttachmentFileName.generated("VoiceNote", "m4a", at, SampleScenarios.timeZone) shouldBe "VoiceNote-20261010-090000.m4a"
        AttachmentFileName.generated("Photo", "heic", at, ZoneId.of("UTC")) shouldBe "Photo-20261010-070000.heic"
    }

    @Test fun contentTypeFallsBackToTheExtensionTable() {
        AttachmentContentType.resolve("public.heic", "x.jpg") shouldBe "public.heic"
        AttachmentContentType.resolve(null, "x.JPG") shouldBe "public.jpeg"
        AttachmentContentType.resolve("  ", "a.pdf") shouldBe "com.adobe.pdf"
        AttachmentContentType.resolve("bad type", "v.m4a") shouldBe "com.apple.m4a-audio"
        AttachmentContentType.resolve("image/png", "v.png") shouldBe "public.png" // Android reports MIME types
        AttachmentContentType.resolve(null, "blob") shouldBe "public.data"
    }
}

class AttachmentLinkTests {
    /** The results of the Swift code (Foundation's URL) for the same inputs. */
    @Test fun acceptsWebLinksLikeSwift() {
        mapOf(
            "https://example.com/a?b=1" to "https://example.com/a?b=1", "  http://example.com  " to "http://example.com",
            "example.com/x" to "https://example.com/x", "example.com:8080/x" to "https://example.com:8080/x", "localhost:3000" to "https://localhost:3000",
            "HTTPS://Example.com" to "HTTPS://Example.com", "https://škola.sk/žiaci?x=ž#č" to "https://xn--kola-f6a.sk/%C5%BEiaci?x=%C5%BE#%C4%8D",
            "https://ŠKOLA.sk" to "https://xn--kola-f6a.sk", "https://пример.рф/x" to "https://xn--e1afmkfd.xn--p1ai/x", "https://日本語。jp" to "https://xn--wgv71a119e.jp",
            "https://a.b/%zz" to "https://a.b/%25zz", "https://a.b/%41" to "https://a.b/%41", "https://a.b/%41%zz" to "https://a.b/%2541%25zz",
            "https://a.b:/x" to "https://a.b:/x", "https://a.b/[x]" to "https://a.b/%5Bx%5D", "https://a.b/|{}^`\"<>\\" to "https://a.b/%7C%7B%7D%5E%60%22%3C%3E%5C",
            "https://[::1]/x" to "https://[::1]/x", "https://a_b.com" to "https://a_b.com", "https://a.b?q=[1]&r=a+b" to "https://a.b?q=%5B1%5D&r=a+b",
            "https://a.b#f#g" to "https://a.b#f%23g", "https://a.b/😀" to "https://a.b/%F0%9F%98%80",
        ).forEach { (input, url) -> AttachmentLink.validated(input) shouldBe url }
    }

    @Test fun rejectsOtherSchemesAndDisguises() {
        for (bad in listOf(
            "javascript:alert(1)", "file:///etc/passwd", "tel:123", "mailto:a@b.c", "ftp://example.com", "data:text/html,hi", "https://",
            "https://bank.com@evil.example", "https://exa mple.com", "", "   ", "https://exa\nmple.com", "https://exa\u0007mple.com", "sms:+421",
            "x-apple-health://", "https://user:pw@host.com", "https://@h.com", "https://.com", "https:///x", "https://a.b:x/", "//a.b/c", "https://a.b\\c",
            "https://example.com/" + "a".repeat(3_000),
        )) AttachmentLink.validated(bad) shouldBe null
    }

    @Test fun hosts() {
        AttachmentLink.host("https://www.example.com/a") shouldBe "www.example.com"
        AttachmentLink.host("https://xn--kola-f6a.sk/a") shouldBe "škola.sk"
        AttachmentLink.host(null) shouldBe null
    }
}

class AttachmentPolicyTests {
    @Test fun quotaComesFromTheEntitlementsInMegabytes() {
        val free = AttachmentQuota(PolicyEntitlements(Tier.free))
        free.limitBytes shouldBe 100_000_000L
        AttachmentQuota(PolicyEntitlements(Tier.pro)).limitBytes shouldBe 2_000_000_000L
        AttachmentQuota(AllAccessEntitlements) shouldBe AttachmentQuota.unlimited
        expect(free.allows(1_000_000, currentUsage = 99_000_000) && !free.allows(1_000_001, currentUsage = 99_000_000))
        free.available(150_000_000) shouldBe 0L
        expect(AttachmentQuota.unlimited.allows(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test fun liveIDsSkipTombstonedRefsAndTasksButKeepUnknownKinds() {
        val live = ref(newID())
        val future = ref(newID()).copy(kind = AttachmentKind("sketch")) // written by a newer app version
        AttachmentReferences.liveIDs(withTasks(task(live, ref(newID(), deleted = true), future), task(ref(newID()), deleted = true))) shouldBe
            setOf(live.id.uuid, future.id.uuid)
        DynamicL10nKeys.attachmentKind(future.kind) shouldBe "attachments.kind.unknown"
    }

    @Test fun visibleOrderReorderAndNextIndex() {
        val ids = List(4) { newID<AttachmentRef>() }
        val (a, b, c, gone) = ids
        val refs = listOf(ref(a, sortIndex = 2), ref(b), ref(gone, deleted = true, sortIndex = 9), ref(c, sortIndex = 1))
        AttachmentReferences.visible(refs).map { it.id } shouldBe listOf(b, c, a)
        AttachmentReferences.nextSortIndex(refs) shouldBe 3
        AttachmentReferences.nextSortIndex(emptyList()) shouldBe 0
        AttachmentReferences.nextSortIndex(listOf(ref(a, sortIndex = Int.MAX_VALUE))) shouldBe Int.MAX_VALUE
        val moved = AttachmentReferences.reordered(refs, listOf(a, b, c))
        AttachmentReferences.visible(moved).map { it.id } shouldBe listOf(a, b, c)
        moved.first { it.id == gone }.sortIndex shouldBe 9 // tombstones untouched
    }

    @Test fun cleanupGateRequiresALoadedWritableSavedDatabase() {
        // loaded, read-only, problem, recovered, save failed: only the clean combination may run.
        val good = listOf(true, false, false, false, false)
        fun mayRun(f: List<Boolean>) = AttachmentCleanupGate.mayRun(f[0], f[1], f[2], f[3], f[4])
        expect(mayRun(good))
        for (index in good.indices) expect(!mayRun(good.with(index) { !this }), index)
    }

    @Test fun editorProtectionOnlyGrows() {
        val protection = AttachmentEditorProtection()
        val a = ref(newID())
        val b = ref(newID(), deleted = true)
        val copying: EntityID<AttachmentRef> = newID()
        // Removing b from the draft does not unprotect it; an import that is still copying is protected too.
        listOf(protection.record(listOf(a, b)), protection.record(listOf(a)), protection.record(copying), protection.record(copying)) shouldBe
            listOf(true, false, true, false)
        protection.ids shouldBe setOf(a.id.uuid, b.id.uuid, copying.uuid)
    }

    @Test fun policyKeepsLiveProtectedAndRecentFolders() {
        val now = SampleScenarios.referenceNow
        val (live, protected, recent, old, future) = List(5) { UUID.randomUUID() }
        val entries = listOf(live to 100, protected to 100, recent to 23, old to 24, future to -5)
            .map { (id, hours) -> AttachmentDirectoryEntry(id, 1, now - Duration.ofHours(hours.toLong())) }
        AttachmentCleanupPolicy().deletable(entries, setOf(live), setOf(protected), now) shouldBe listOf(old)
    }
}

class FileAttachmentStoreTests {
    private val t0 = SampleScenarios.referenceNow
    private val unlimited = AttachmentQuota.unlimited
    private var now = t0

    private fun withStore(grace: Long = 24, body: (FileAttachmentStore, File) -> Unit) = withTempDirectory { base ->
        body(FileAttachmentStore(FileAttachmentStore.root(base), AttachmentCleanupPolicy(Duration.ofHours(grace)), { now }), base)
    }
    private fun FileAttachmentStore.add(
        id: EntityID<AttachmentRef>, size: Int = 10, name: String = "f.bin", quota: AttachmentQuota = unlimited, bytes: ByteArray = ByteArray(size),
    ) = importStream({ bytes.inputStream() }, null, id, name, null, quota)
    private fun later(hours: Long) { now = t0 + Duration.ofHours(hours) }
    private fun FileAttachmentStore.staged() = File(root, FileAttachmentStore.stagingName).list().orEmpty().toList()
    private fun FileAttachmentStore.ids() = entries().map { it.id }.toSet()

    @Test fun importIsStoredUnderTheIDWithSanitisedName() = withStore { store, _ ->
        val id: EntityID<AttachmentRef> = newID()
        val stored = store.add(id, name = "../Úloha:1.txt", bytes = "hello".toByteArray())
        stored shouldBe StoredAttachmentFile("Úloha_1.txt", 5, "public.plain-text")
        val file = store.file(id, stored.fileName)!!
        file.path.replace('\\', '/').split('/').takeLast(3) shouldBe listOf("Attachments", id.uuidString, "Úloha_1.txt")
        file.readText() shouldBe "hello"
        store.totalUsage() shouldBe 5L
        // Unsafe or missing names never resolve.
        for (name in listOf("../${id.uuidString}/${stored.fileName}", null)) store.file(id, name) shouldBe null
        store.file(newID(), stored.fileName) shouldBe null
    }

    @Test fun importFileCopiesAtomicallyAndLeavesNoStaging() = withStore { store, base ->
        val source = File(base, "source.pdf").apply { writeBytes(ByteArray(200_000) { (it % 251).toByte() }) }
        source.setLastModified((t0 - Duration.ofHours(1_000)).toEpochMilli()) // the copy is stamped with the import time
        val id: EntityID<AttachmentRef> = newID()
        val stored = store.importFile(source, id, "Worksheet.pdf", "com.adobe.pdf", unlimited)
        stored.byteCount shouldBe 200_000L
        val file = store.file(id, stored.fileName)!!
        expect(file.readBytes().contentEquals(source.readBytes()) && store.staged().isEmpty())
        store.entries().single().lastModified shouldBe t0
        // IDs are never reused: a second import fails and keeps the first file.
        expectThrows<AttachmentStoreError.AlreadyExists> { store.add(id) }
        file.length() shouldBe 200_000L
    }

    @Test fun unreadableSourcesStoreNothing() = withStore { store, base ->
        fun failing(read: () -> Int) = object : java.io.InputStream() {
            override fun read() = read()
            override fun read(buffer: ByteArray, offset: Int, length: Int) = read()
        }
        expectThrows<AttachmentStoreError.SourceUnreadable> { store.importFile(File(base, "missing.pdf"), newID(), "m.pdf", null, unlimited) }
        val sources = listOf<() -> java.io.InputStream?>(
            { null }, { throw java.io.FileNotFoundException() }, { throw SecurityException() }, { failing { throw java.io.IOException("lost") } },
        )
        for (open in sources) expectThrows<AttachmentStoreError.SourceUnreadable> { store.importStream(open, null, newID(), "m.pdf", null, unlimited) }
        expect(store.entries().isEmpty() && store.staged().isEmpty())
    }

    @Test fun quotaRefusesFilesThatDoNotFitAndCountsTotalUsage() = withStore { store, base ->
        val quota = AttachmentQuota(100)
        store.add(newID(), 60, quota = quota)
        store.add(newID(), 30, quota = quota)
        val big = File(base, "big.bin").apply { writeBytes(ByteArray(50)) }
        expectThrows<AttachmentStoreError.QuotaExceeded> { store.importFile(big, newID(), "big.bin", null, quota) } shouldBe
            AttachmentStoreError.QuotaExceeded(50, 10)
        // A provider that reports no size, or a wrong one: the copied bytes decide.
        for (reported in listOf(null, 1L)) expectThrows<AttachmentStoreError.QuotaExceeded> {
            store.importStream({ ByteArray(11).inputStream() }, reported, newID(), "c.bin", null, quota)
        }
        expect(store.entries().size == 2 && store.staged().isEmpty())
        store.add(newID(), 10, quota = quota)
        store.totalUsage() shouldBe 100L
    }

    @Test fun deleteRemovesOnlyThatFolder() = withStore { store, _ ->
        val (a, b) = List(2) { newID<AttachmentRef>() }
        store.add(a, 3)
        store.add(b, 4)
        repeat(2) { store.deleteFiles(a) } // idempotent
        store.ids() shouldBe setOf(b.uuid)
        store.totalUsage() shouldBe 4L
    }

    @Test fun orphanCleanupHonoursLiveTombstonedAndGrace() = withStore { store, _ ->
        val ids = List(4) { newID<AttachmentRef>() }
        val (live, tombstoned, neverSaved, fresh) = ids
        for (id in listOf(live, tombstoned, neverSaved)) store.add(id)
        later(30)
        store.add(fresh)
        val report = store.cleanUpOrphans(AttachmentReferences.liveIDs(withTasks(task(ref(live), ref(tombstoned, deleted = true)))))
        report.deleted.toSet() shouldBe setOf(tombstoned.uuid, neverSaved.uuid)
        report.copy(deleted = emptyList()) shouldBe AttachmentCleanupReport(freedBytes = 20, kept = 2)
        store.ids() shouldBe setOf(live.uuid, fresh.uuid)
        later(10_000) // a live file is never deleted, however old it is
        store.cleanUpOrphans(setOf(live.uuid)).deleted shouldBe listOf(fresh.uuid)
        store.ids() shouldBe setOf(live.uuid)
    }

    @Test fun openEditorProtectionPreventsDeletionUntilClearedOrReplaced() = withStore(grace = 1) { store, _ ->
        val (kept, stale) = List(2) { newID<AttachmentRef>().also { store.add(it) } }
        val (editor, other) = List(2) { UUID.randomUUID() }
        store.setProtectedIDs(setOf(kept.uuid, stale.uuid), editor)
        store.setProtectedIDs(emptySet(), other)
        later(48)
        store.clearProtection(other)
        store.cleanUpOrphans(emptySet()).deleted shouldBe emptyList()
        store.setProtectedIDs(setOf(kept.uuid), editor) // the owner's set is replaced, not merged
        store.cleanUpOrphans(emptySet()).deleted shouldBe listOf(stale.uuid)
        store.clearProtection(editor)
        store.cleanUpOrphans(emptySet()).deleted shouldBe listOf(kept.uuid)
    }

    @Test fun cleanupIgnoresForeignEntriesAndRemovesAbandonedStaging() = withStore(grace = 1) { store, _ ->
        val foreign = File(store.root, "not-a-uuid").apply { mkdirs() }
        val loose = File(store.root, "loose.txt").apply { writeText("x") }
        val (stale, current) = listOf(2L, 0L).map { hours ->
            File(store.root, "${FileAttachmentStore.stagingName}/${UUID.randomUUID()}").apply {
                mkdirs()
                File(this, "partial.bin").apply { writeBytes(ByteArray(5)) }.setLastModified((t0 - Duration.ofHours(hours)).toEpochMilli())
                setLastModified((t0 - Duration.ofHours(hours)).toEpochMilli())
            }
        }
        store.cleanUpOrphans(emptySet()) shouldBe AttachmentCleanupReport(removedStaging = 1)
        expect(foreign.exists() && loose.exists() && !stale.exists() && current.exists())
        store.totalUsage() shouldBe 0L // staging and foreign entries are not usage
    }

    @Test fun foldersAreNotImported() = withStore { store, base ->
        val folder = File(base, "Essay.pages").apply { mkdirs() }
        expectThrows<AttachmentStoreError.NotARegularFile> { store.importFile(folder, newID(), folder.name, null, unlimited) }
        store.entries() shouldBe emptyList()
    }

    /** Symbolic links are neither imported nor counted nor followed by the cleanup. */
    @Test fun linksAreIgnoredAndTheirTargetSurvives() = withStore(grace = 1) { store, base ->
        val outside = File(base, "outside").apply { mkdirs() }
        val precious = File(outside, "precious.bin").apply { writeBytes(ByteArray(7)) }
        store.root.mkdirs()
        val linked = File(store.root, UUID.randomUUID().uuidString)
        try {
            java.nio.file.Files.createSymbolicLink(linked.toPath(), outside.toPath())
        } catch (_: java.nio.file.FileSystemException) {
            org.junit.jupiter.api.Assumptions.abort<Unit>("this Windows account may not create symbolic links")
        }
        val link = java.nio.file.Files.createSymbolicLink(File(base, "link.bin").toPath(), precious.toPath()).toFile()
        expectThrows<AttachmentStoreError.NotARegularFile> { store.importFile(link, newID(), "x", null, unlimited) }
        later(100)
        store.cleanUpOrphans(emptySet()).deleted shouldBe emptyList()
        expect(store.entries().isEmpty() && store.totalUsage() == 0L && precious.exists() && linked.exists())
    }

    @Test fun cleanupOnAMissingRootIsANoOp() = withStore { store, _ ->
        store.cleanUpOrphans(emptySet()) shouldBe AttachmentCleanupReport()
        store.totalUsage() shouldBe 0L
    }
}
