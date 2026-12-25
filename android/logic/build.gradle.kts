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
}
