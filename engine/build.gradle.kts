plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

base { archivesName = "kotlin-compiler-multiplatform-jvm" }

kotlin { jvmToolchain(21) }

java { withSourcesJar() }

/** Kotlin/Wasm's standard library for JavaScript, which a page's Kotlin is resolved over. */
val wasmStdlib = configurations.create("wasmStdlib") { isTransitive = false }

dependencies {
    implementation(libs.kotlin.compiler)
    implementation(libs.bundles.kotlin.plugins)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
    wasmStdlib(variantOf(libs.kotlin.stdlib.wasm) { artifactType("klib") })
}

tasks.test {
    useJUnitPlatform()
    val stdlib: FileCollection = wasmStdlib
    inputs.files(stdlib).withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dstdlib=${stdlib.singleFile}") }
}

publishing {
    publications.create<MavenPublication>("maven") {
        artifactId = "kotlin-compiler-multiplatform-jvm"
        from(components["java"])
    }
}

/** What an image of the engine is made of: its jars, and the standard library as `stdlib.klib`. */
tasks.register<Sync>("image") {
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    from(wasmStdlib) { rename { "stdlib.klib" } }
    into(layout.buildDirectory.dir("image"))
}
