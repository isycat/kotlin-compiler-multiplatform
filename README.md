# kotlin-compiler-multiplatform

Kotlin's compiler (K2) kept running where an editor needs it: it checks code as it is typed, completes names and says what
they stand for. The code is Kotlin/Wasm for JavaScript, with Kotlin's standard library. It is compiler 2.5.0.

| Package (`com.isycat`) | For |
|---|---|
| `kotlin-compiler-multiplatform-browser` | A web page: the compiler as WebAssembly, in a worker. No server, and the code stays in the page |
| `kotlin-compiler-multiplatform-jvm` | A JVM, 21 or later |

They are on `https://repo.isycat.com`: releases, and `-SNAPSHOT` versions from every push to `main`.

## In a page

The package is a zip of files to serve from the page's own address, `k2.wasm` as `application/wasm` and compressed: 61 MB,
23 MB with gzip. With Gradle:

```kotlin
val compiler = configurations.create("compiler")
dependencies { compiler("com.isycat:kotlin-compiler-multiplatform-browser:0.1.0-SNAPSHOT") }

tasks.register<Sync>("page") {
    from("src")
    from(provider { zipTree(compiler.singleFile) }) { into("kotlin") }
    inputs.files(compiler)
    into(layout.buildDirectory.dir("page"))
}
```

`<script src="kotlin/browser.js"></script>` then gives the page `dittoK2`. The first request loads the compiler:

```js
const problems = JSON.parse(await dittoK2(JSON.stringify(["check", [["Main.kt", "val n: Int = missing"]]])))
// [[0, "UNRESOLVED_REFERENCE", true, 13, 20, "Unresolved reference 'missing'."]]
```

- Its promise has a `cancel()`, which drops a request not begun yet: an editor asks again with every edit.
- While the compiler loads, the window gets `dittok2` events, their `detail` `{loaded, size}` in bytes, then `{ready: true}`
  or `{failed: why}`.
- Without garbage collected WebAssembly `dittoK2` is not there. Chrome and Edge have it from 119, Firefox from 120, Safari from 18.2.
- A browser's stack is smaller than a JVM's: code nested some 80 lambdas, or 300 calls, deep is answered with a failure. The
  next request works.

[`example`](example) is a whole page with it: `./gradlew -p example page` gathers it in `example/build/page`.

## Requests

A request is a line of JSON, `[what, sources, ...]`, a source `[path, text]`. The sources are one module. Offsets are in
UTF-16 units.

| Request | Answer |
|---|---|
| `["check", sources]` | Every source's problems, each `[source, kind, is an error, start, end, message]` |
| `["check", sources, source]` | Those of the one with that index |
| `["complete", sources, source, start, end]` | The offers for the word typed from `start` to `end`, each `[name, kind, detail, what is put in, where the caret goes in that]` |
| `["describe", sources, source, offset]` | `[what the name there stands for]`, or `[null]` |

A failure is answered with a string, its name. On a JVM `KotlinSession(libraries).answer(request)` takes the same requests, over
the klibs of Kotlin/Wasm's libraries for JavaScript (`org.jetbrains.kotlin:kotlin-stdlib-wasm-js`).

## Speed

In headless Chromium, on a Linux machine with 4 cores:

| | |
|---|---|
| Start and first answer | 1.9 s |
| An edit of two small files | 10 to 30 ms |
| 872 lines, first check | 1.6 s |
| 1,339 lines, an edit | 1.3 to 1.7 s |
| A completion in those | 0.15 s |

## Building

`./gradlew :engine:test` tests the engine on a JVM. The page's files are made on Linux x64 with 11 GB of free memory and
Python 3.12, in some 4 minutes:

```sh
./gradlew :engine:image && ./gradlew --stop && python3 browser/image.py
node browser/test.cjs chrome   # with playwright-core
```

[`image.py`](browser/image.py) compiles the engine ahead of time with GraalVM's Web Image. [`browser/image`](browser/image)
holds its entry point, what GraalVM's WebAssembly backend can't build replaced, and the reflection the compiler uses. After a new
Kotlin version, make that last file again: run `KotlinSession` on GraalVM with
`-agentlib:native-image-agent=config-output-dir=<directory>` and send it some of every request.

CI ([`ci.yml`](.github/workflows/ci.yml)) tests the engine on Windows, Linux and macOS and the page in Chrome, Edge, Firefox and
WebKit, then publishes: a push to `main` the snapshot of `gradle.properties`' version, a tag `release-<version>` that version.

## Licences

This repository's code is under the [AGPL 3.0](LICENSE). Kotlin's compiler is under the Apache License 2.0. The page's files also
hold parts of GraalVM, whose terms let what it makes be given away free of charge. The texts are in the package's `licences` directory.
