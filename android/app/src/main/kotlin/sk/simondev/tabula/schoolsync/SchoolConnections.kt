package sk.simondev.tabula.schoolsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.CalendarLinkConnection
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.sync.BackupArchive
import sk.simondev.tabula.logic.schoolsync.BakalariConnection
import sk.simondev.tabula.logic.schoolsync.BakalariFixtureWire
import sk.simondev.tabula.logic.schoolsync.BakalariHttpsWire
import sk.simondev.tabula.logic.schoolsync.BakalariSync
import sk.simondev.tabula.logic.schoolsync.CalendarLinkSync
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import sk.simondev.tabula.logic.schoolsync.EduPageFixtureWire
import sk.simondev.tabula.logic.schoolsync.EduPageHttpsWire
import sk.simondev.tabula.logic.schoolsync.EduPageSync
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.logic.schoolsync.AISClient
import sk.simondev.tabula.logic.schoolsync.AISConnection
import sk.simondev.tabula.logic.schoolsync.AISFixtureWire
import sk.simondev.tabula.logic.schoolsync.AISSync
import sk.simondev.tabula.logic.schoolsync.MAISConnection
import sk.simondev.tabula.logic.schoolsync.MAISFixtureWire
import sk.simondev.tabula.logic.schoolsync.MAISSync
import sk.simondev.tabula.logic.schoolsync.MemoryKeys
import sk.simondev.tabula.logic.schoolsync.SchoolConnectionStore
import sk.simondev.tabula.logic.schoolsync.SchoolSyncHost
import sk.simondev.tabula.logic.schoolsync.SecretKeys
import sk.simondev.tabula.logic.schoolsync.schoolSyncResult
import sk.simondev.tabula.logic.state.BackupFolder
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** An AES-256 key in the Android Keystore: it cannot be read out, and a copied app folder opens nothing on another phone (S9). */
private class KeystoreKeys(private val alias: String) : SecretKeys {
    private val store by lazy { KeyStore.getInstance(provider).apply { load(null) } }

    override fun key(): SecretKey? = store.getKey(alias, null) as SecretKey?

    override fun create(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
        )
    }.generateKey()

    override fun delete() = store.deleteEntry(alias)
    override fun isLost(error: Exception) = error is KeyPermanentlyInvalidatedException

    private companion object { const val provider = "AndroidKeyStore" }
}

/** What every school connection gets from the app. */
private class ModelHost(private val model: AppModel, private val isActive: () -> Boolean) : SchoolSyncHost {
    override val database: TabulaDatabase? get() = model.database
    override val isReadOnly: Boolean get() = model.isReadOnly
    override val now: Instant get() = model.now
    override val today: LocalDate get() = model.today
    override val timeZone: ZoneId get() = model.calendarContext.timeZone
    override val languages: List<String> get() = listOf(model.formatter.locale.language)
    override val isAppActive: Boolean get() = isActive()
    override suspend fun load() = model.load()
    override fun apply(mutation: DatabaseMutation): CalendarLinkApply = when (val result = model.apply(mutation)) {
        is ApplyResult.Applied -> CalendarLinkApply.applied
        is ApplyResult.Failed -> result.error.schoolSyncResult
        is ApplyResult.Rejected, ApplyResult.ReadOnly -> CalendarLinkApply.refused
    }
    override suspend fun flush(): Boolean = model.flushForSync()
    override suspend fun backUp(label: String): Boolean {
        val current = model.database ?: return false
        val now = model.now
        return withContext(Dispatchers.IO) {
            runCatching { BackupFolder.write(BackupArchive.make(current, now), label, BackupFolder.file(model.environment.storeDirectory)) }.isSuccess
        }
    }
}

/** Where the connection [name] of this phone lives. Seed runs keep theirs in their throwaway folder, with a key that is gone with the process. */
private fun <C : JSONEncodable> store(context: Context, model: AppModel, name: String, decoder: JSONDecodable<C>): SchoolConnectionStore<C> {
    val isSeed = model.environment.seed != null
    return SchoolConnectionStore(
        File(if (isSeed) model.environment.storeDirectory else context.noBackupFilesDir, name), decoder, if (isSeed) MemoryKeys() else KeystoreKeys("tabula.$name"),
    )
}

private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

fun calendarLinkSync(context: Context, model: AppModel, isAppActive: () -> Boolean) =
    CalendarLinkSync(ModelHost(model, isAppActive), store(context, model, "calendar-link", CalendarLinkConnection), scope())

/** Seed runs (debug builds only) talk to the made-up universities, never to a real one. Nothing else can open one, whatever a connection file says (S2). */
fun aisSync(context: Context, model: AppModel, isAppActive: () -> Boolean): AISSync {
    val isSeed = BuildConfig.DEBUG && model.environment.seed != null
    val wire = if (isSeed) AISFixtureWire(model.today) else EduPageHttpsWire()
    return AISSync(
        ModelHost(model, isAppActive), store(context, model, "ais", AISConnection), scope(),
        { id -> (if (isSeed) listOf(AISFixtureWire.ais2, AISFixtureWire.uis).firstOrNull { it.id == id } else null) ?: AISUniversity.named(id) },
    ) { university, pacer -> AISClient(university, wire, pacer) }
}

/** Seed runs (debug builds only) talk to the made-up university, never to a real one. */
fun maisSync(context: Context, model: AppModel, isAppActive: () -> Boolean) = MAISSync(
    ModelHost(model, isAppActive), store(context, model, "mais", MAISConnection), scope(),
    if (BuildConfig.DEBUG && model.environment.seed != null) MAISFixtureWire(model.today) else EduPageHttpsWire(),   // the same bytes-only wire (S3)
)

/** Seed runs (debug builds only) talk to the made-up school, never to a real one. */
fun bakalariSync(context: Context, model: AppModel, isAppActive: () -> Boolean) = BakalariSync(
    ModelHost(model, isAppActive), store(context, model, "bakalari", BakalariConnection), scope(),
    if (BuildConfig.DEBUG && model.environment.seed != null) BakalariFixtureWire(model.today) else BakalariHttpsWire(),   // its own GET-only wire (S4)
)

/** Seed runs (debug builds only) talk to the made-up school, never to a real one. */
fun eduPageSync(context: Context, model: AppModel, isAppActive: () -> Boolean) = EduPageSync(
    ModelHost(model, isAppActive), store(context, model, "edupage", EduPageConnection), scope(),
    if (BuildConfig.DEBUG && model.environment.seed != null) EduPageFixtureWire() else EduPageHttpsWire(),
)
