plugins {
    java
    application
    id("com.isycat.kotlin-compiler-multiplatform")
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

// `kotlinc` itself, with no code of its own around it.
application { mainClass = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler" }

// Any plugin's jar can be given to it as it runs: none is on its class path.
tasks.nativeImage {
    loadsPlugins = true
    // For a machine with little memory, as GitHub's Macs are: -PimageArguments="-Ob -J-Xmx9g".
    arguments.addAll(providers.gradleProperty("imageArguments").map { it.split(" ") }.orElse(emptyList()))
}

/** For test.py: plugins that the image isn't built with, and the libraries of the code they compile. */
val plugins = configurations.create("plugins") { isTransitive = false }
val libraries = configurations.create("libraries") { isTransitive = false }

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0")
    for (name in listOf("allopen", "compose", "serialization")) plugins("org.jetbrains.kotlin:kotlin-$name-compiler-plugin-embeddable:2.5.0")
    // Not JetBrains' own.
    plugins("dev.drewhamilton.poko:poko-compiler-plugin:0.23.2")
    plugins("dev.zacsweers.metro:compiler:1.6.1")
    libraries("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    libraries("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0")
    libraries("org.jetbrains.compose.runtime:runtime-desktop:1.8.2")
    libraries("dev.drewhamilton.poko:poko-annotations-jvm:0.23.2")
    libraries("dev.zacsweers.metro:runtime-jvm:1.6.1")
}

tasks.register<Sync>("testFiles") {
    into(layout.buildDirectory.dir("testFiles"))
    into("plugins") { from(plugins) }
    into("libraries") { from(libraries) }
}
