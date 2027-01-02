plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
evaluationDependsOn(":core")
dependencies {
    api(project(":core"))
    api(libs.coroutines.core)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.icu4j) // stands in for android.icu
    testImplementation(rootProject.project(":core").extensions.getByType<SourceSetContainer>()["test"].output) // Fixture, Golden, TestRNG …
    testRuntimeOnly(libs.junit.launcher)
}
tasks.test {
    useJUnitPlatform()
    maxParallelForks = 4
    // Golden files and OCR fixtures shared with the iOS tests.
    systemProperty("tabula.repo", rootDir.parentFile.absolutePath)
    // Read from the repository, so Gradle must be told: a new golden file or Swift fixture runs the tests again.
    val repo = rootDir.parentFile
    inputs.dir("$repo/android/golden").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("$repo/Packages/TimetableCore/Tests/Fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("$repo/Resources/Localizable.xcstrings").withPathSensitivity(PathSensitivity.RELATIVE)
    // The longer random golden files (tools/golden/run.sh): without this, another file would answer with the cached result of the last run.
    for (name in listOf("TABULA_SCHOOL")) System.getenv(name)?.let { inputs.file(it).withPropertyName(name).withPathSensitivity(PathSensitivity.NONE) }
    inputs.dir("$repo/android/l10n/overrides").withPathSensitivity(PathSensitivity.RELATIVE)
}
