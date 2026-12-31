import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

/**
 * What the privacy texts and the store forms promise, checked on the merged RELEASE manifest and the sources before every release build and app
 * test: nothing but the known components and permissions, no Google transport for diagnostics, no clear text, backup only when end-to-end
 * encrypted, one place that opens connections. A new library that adds a component fails here: find out what it sends before adding it to
 * `manifest-allowed.txt`.
 */
abstract class PrivacyCheck : DefaultTask() {
    @get:InputFile abstract val manifest: RegularFileProperty
    @get:InputFile abstract val allowed: RegularFileProperty
    @get:InputFile @get:Optional abstract val backupRules: RegularFileProperty
    @get:InputFiles abstract val sources: ConfigurableFileCollection

    @TaskAction fun check() {
        val problems = ArrayList<String>()
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest.get().asFile)
        fun elements(tag: String) = document.getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }

        val names = listOf("uses-permission", "uses-permission-sdk-23", "service", "receiver", "provider", "activity", "activity-alias", "meta-data")
            .flatMap(::elements).map { it.getAttribute("android:name") }.filter { !it.startsWith("sk.simondev.tabula.") }.toSet()
        problems += names.filter { "datatransport" in it }.map { "Google's diagnostics transport is back: $it" }
        problems += (names - allowed.get().asFile.readLines().toSet()).sorted().map { "not in ${allowed.get().asFile.name}: $it" }

        val application = elements("application").single()
        if (application.getAttribute("android:usesCleartextTraffic") != "false") problems += "usesCleartextTraffic is not false"
        for (attribute in listOf("networkSecurityConfig", "fullBackupContent"))
            if (application.hasAttribute("android:$attribute")) problems += "$attribute is set: extend this check first"
        val rules = backupRules.orNull?.asFile
        if (rules == null) {
            if (application.getAttribute("android:allowBackup") != "false") problems += "allowBackup is not false"
        } else {
            if (application.getAttribute("android:dataExtractionRules") != "@xml/${rules.nameWithoutExtension}") problems += "other dataExtractionRules than ${rules.name}"
            if ("<cloud-backup disableIfNoEncryptionCapabilities=\"true\">" !in rules.readText()) problems += "${rules.name}: cloud backup also without end-to-end encryption"
        }

        val forbidden = Regex(
            "openConnection|openStream\\(|URLConnection|java\\.net\\.(URL\\b|\\w*Socket\\b|http)|javax\\.net|okhttp|ktor|WebView|DownloadManager|HttpResponseCache|" +
                "Cookie(Manager|Handler)|ANDROID_ID",
        )
        for (file in sources) if (file.name != "TabulaConnection.kt") file.readLines().forEachIndexed { index, line ->
            if (forbidden.containsMatchIn(line.substringBefore("// "))) problems += "${file.name}:${index + 1} goes round TabulaConnection or reads a device ID: ${line.trim()}"
        }
        if (problems.isNotEmpty()) throw GradleException("privacyCheck (${manifest.get().asFile}):\n" + problems.joinToString("\n"))
    }
}

subprojects {
    plugins.withId("com.android.application") {
        val check = tasks.register<PrivacyCheck>("privacyCheck") {
            allowed = file("manifest-allowed.txt")
            file("src/main/res/xml/data_extraction_rules.xml").let { if (it.exists()) backupRules = it }
            sources.from(rootProject.fileTree(rootDir) { include("*/src/main/**/*.kt", "*/src/debug/**/*.kt", "*/src/release/**/*.kt") })
        }
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withBuildType("release")) { variant -> check.configure { manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST) } }
        }
        tasks.configureEach { if (name in setOf("assembleRelease", "bundleRelease", "testDebugUnitTest")) dependsOn(check) }
    }
}
