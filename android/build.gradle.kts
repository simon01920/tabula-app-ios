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

    /**
     * Bakaláři (SCHOOL_SYNC_BAKALARI §5a S4): its requests leave only through `BakalariHttpsWire` (and the made-up school of debug builds), which takes
     * nothing but a `BakalariRequest`. Refused: any other wire, one that takes an address, and Bakaláři code that reaches another transport.
     */
    private fun bakalariProblems(name: String, code: String): List<String> {
        val problems = ArrayList<String>()
        // Without what stands in parentheses, a ": BakalariWire" after a class or object is a supertype, never a parameter.
        var outline = code
        do { val before = outline; outline = Regex("\\([^()]*\\)").replace(before, "") } while (outline != before)
        val wire = Regex("\\b(class|object)\\b[^{}=]*:[^{}=]*\\bBakalariWire\\b|(?<!interface )\\bBakalariWire\\s*\\{|\\btypealias\\b[^\\n]*\\bBakalariWire\\b|\\bBakalariWire\\s+as\\b")
        if (name !in setOf("BakalariHttpsWire.kt", "BakalariFixtureWire.kt") && wire.containsMatchIn(outline)) problems += "$name: another BakalariWire"
        if (name == "BakalariClient.kt") {
            val body = Regex("interface BakalariWire \\{([^}]*)\\}").find(code)?.groupValues?.get(1)?.trim()
            if (body != "suspend fun send(request: BakalariRequest): BakalariAnswer") problems += "$name: BakalariWire may take only a BakalariRequest, not: $body"
        }
        if (name == "BakalariHttpsWire.kt" && Regex("\\bTabulaConnection\\.(use|open)\\b").findAll(code).count() != 1) problems += "$name: one place sends"
        if (name.startsWith("Bakalari") && name != "BakalariHttpsWire.kt") {
            Regex("TabulaConnection\\.(use|open)|HttpsFetch\\.get|EduPage\\w*(Wire|Client)|InetAddress").findAll(code).mapTo(problems) { "$name: ${it.value} is another transport" }
        }
        return problems
    }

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
            "openConnection|openStream\\(|URLConnection|\\w*Socket(Channel)?\\b|java\\.net\\.(URL\\b|http|\\*)|javax\\.net|okhttp|ktor|WebView|DownloadManager|" +
                "HttpResponseCache|Cookie(Manager|Handler)|ANDROID_ID|android_id",
        )
        // The sign-in page of a university (SECURITY_REQUIREMENTS S7): one file may show web pages, and nothing of ours may reach into them.
        val webPages = Regex("WebView|CookieManager")
        val reachesIn = Regex(
            "addJavascriptInterface|evaluateJavascript|[jJ]ava[sS]cript:|addWebMessageListener|postWebMessage|createWebMessageChannel|WebViewCompat|DocumentStart|" +
                "\\bproceed\\(|onReceivedHttpAuthRequest|onReceivedClientCertRequest|setWebContentsDebuggingEnabled|WebChromeClient|DownloadListener|" +
                "load(Data|DataWithBaseURL)\\(|saveWebArchive|allowFileAccess\\w*\\s*=\\s*true|allowContentAccess\\s*=\\s*true|setAllow(File|Content)Access\\w*\\(\\s*true|MIXED_CONTENT_ALWAYS_ALLOW|ThirdPartyCookies",
        )
        // Texts and characters are kept, so that "https://" does not start a comment; a comment becomes its line breaks.
        val tokens = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(\\\\.|[^\"\\\\\\n])*\"|'(\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/")
        for (file in sources) if (!file.invariantSeparatorsPath.endsWith("/logic/src/main/kotlin/sk/simondev/tabula/logic/network/TabulaConnection.kt")) {
            val code = tokens.replace(file.readText()) { token -> if (token.value.startsWith("/")) token.value.filter { it == '\n' } else token.value }
            code.lines().forEachIndexed { index, line ->
                val isSignInPage = file.name == "SchoolSignInWebView.kt"
                if (reachesIn.containsMatchIn(line)) problems += "${file.name}:${index + 1} reaches into a web page or weakens it: ${line.trim()}"
                if (forbidden.containsMatchIn(if (isSignInPage) webPages.replace(line, "") else line)) problems += "${file.name}:${index + 1} goes round TabulaConnection or reads a device ID: ${line.trim()}"
            }
            problems += bakalariProblems(file.name, code)
        }
        if (problems.isNotEmpty()) throw GradleException("privacyCheck (${manifest.get().asFile}):\n" + problems.joinToString("\n"))
    }
}

/**
 * ML Kit makes its parts by reflection from the names in the manifest. When R8 removes a constructor, only release builds crash, at the first photo
 * or QR code. `usage.txt` lists what R8 removed.
 */
abstract class RegistrarCheck : DefaultTask() {
    @get:InputFile abstract val manifest: RegularFileProperty
    @get:InputFile abstract val mapping: RegularFileProperty

    @TaskAction fun check() {
        val prefix = "com.google.firebase.components:"
        val registrars = Regex("\"$prefix([\\w.]+)\"").findAll(manifest.get().asFile.readText()).map { it.groupValues[1] }.toSet()
        if (registrars.isEmpty()) throw GradleException("registrarCheck: no $prefix entry in the manifest; ML Kit works differently now, look at this check")
        val lost = ArrayList<String>()
        var type = ""
        // "a.b.Type:" and its removed members below, or "a.b.Type" alone when all of it is gone.
        for (line in mapping.get().asFile.resolveSibling("usage.txt").readLines()) {
            if (!line.startsWith(" ")) type = line.removeSuffix(":")
            if (type in registrars && (line == type || "void <init>()" in line)) lost += type
        }
        if (lost.isNotEmpty()) throw GradleException("registrarCheck: R8 removed the constructor of $lost; see app/proguard-rules.pro")
    }
}

subprojects {
    plugins.withId("com.android.application") {
        val check = tasks.register<PrivacyCheck>("privacyCheck") {
            allowed = file("manifest-allowed.txt")
            file("src/main/res/xml/data_extraction_rules.xml").let { if (it.exists()) backupRules = it }
            sources.from(rootProject.fileTree(rootDir) { include("*/src/main/**/*.kt", "*/src/debug/**/*.kt", "*/src/release/**/*.kt") })
        }
        val registrars = tasks.register<RegistrarCheck>("registrarCheck")
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withBuildType("release")) { variant ->
                check.configure { manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST) }
                if (project.name == "app") registrars.configure {
                    manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
                    mapping = variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE)
                }
            }
        }
        val release = setOf("assembleRelease", "bundleRelease", "packageRelease", "installRelease")
        tasks.configureEach {
            if (name in release || name == "testDebugUnitTest") dependsOn(check)
            if (name in release && project.name == "app") dependsOn(registrars)
        }
    }
}
