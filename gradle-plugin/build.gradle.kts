plugins { `java-gradle-plugin` }

base { archivesName = "kotlin-compiler-multiplatform-gradle-plugin" }

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
    withSourcesJar()
}

tasks.compileJava { options.release = 17 }

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("**/version.txt") { expand("version" to version) }
}

gradlePlugin {
    plugins.create("images") {
        id = "com.isycat.kotlin-compiler-multiplatform"
        implementationClass = "com.isycat.kotlin.compiler.gradle.ImagesPlugin"
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        if (name == "pluginMaven") artifactId = "kotlin-compiler-multiplatform-gradle-plugin"
    }
}
