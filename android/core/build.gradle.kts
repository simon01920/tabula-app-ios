plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api(libs.kotlinx.serialization)
    testImplementation(libs.junit)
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
    inputs.dir("$repo/docs/specs").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("$repo/Resources/Localizable.xcstrings").withPathSensitivity(PathSensitivity.RELATIVE)
}
