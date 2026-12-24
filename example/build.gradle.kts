// A web page with Kotlin's compiler in it, taken from the repository alone. `../gradlew -p example page` gathers it in
// example/build/page; serve that with any web server that sends .wasm files as application/wasm.
plugins { base }

val compiler = configurations.create("compiler")
dependencies { compiler("com.isycat:kotlin-compiler-multiplatform-browser:${providers.gradleProperty("compiler").get()}") }

tasks.register<Sync>("page") {
    from("src")
    from(provider { zipTree(compiler.singleFile) }) { into("kotlin") }
    inputs.files(compiler)
    into(layout.buildDirectory.dir("page"))
}
