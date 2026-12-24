plugins { `java-library` }

base { archivesName = "kotlin-compiler-multiplatform" }

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
    withSourcesJar()
}

dependencies {
    // Kotlin's compiler as JetBrains publishes it. This module's own classes are GraalVM's, read as an image is built.
    api(libs.kotlin.compiler)
    compileOnly(libs.kotlin.stdlib)
    compileOnly(libs.graalvm.nativeimage)
    // Unpacks jars and klibs in a page (WebJars.java).
    implementation(libs.jzlib)
}

publishing {
    publications.create<MavenPublication>("maven") {
        artifactId = "kotlin-compiler-multiplatform"
        from(components["java"])
    }
}
