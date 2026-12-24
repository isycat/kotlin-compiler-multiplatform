# kotlin-compiler-multiplatform

Kotlin's compiler (K2) kept running where an editor needs it: it checks code as it is typed, completes names and says what
they stand for: code for a web page (Kotlin/Wasm for JavaScript), or for a JVM. It is compiler 2.5.0.

| Package (`com.isycat`) | For |
|---|---|
| `kotlin-compiler-multiplatform-browser` | A web page: the compiler as WebAssembly, in a worker. No server, and the code stays in the page |
| `kotlin-compiler-multiplatform-windows-x64`, `-linux-x64`, `-macos-arm64` | A native program: the compiler as a library with C functions, no JVM needed to run it |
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
- A browser's stack is smaller than a JVM's: code nested some 80 lambdas, or 300 calls, deep is answered with a failure, in Safari from between 20 and 40 lambdas. The
  next request works.

[`example`](example) is a whole page with it: `./gradlew -p example page` gathers it in `example/build/page`.

The page's compiler reads code for a web page.

## In a native program

A package is a zip with the library (`kotlin-compiler.dll`, `.so` or `.dylib`, 85 MB, 33 MB zipped), its header and
`graal_isolate.h`. Linux's needs glibc 2.17 or newer.

```c
graal_isolate_t *isolate; graal_isolatethread_t *thread;
graal_create_isolate(NULL, &isolate, &thread);
void *session = kotlin_open(thread, "-jdk\n/usr/lib/jvm/java-21\n-classpath\nlib/a.jar:lib/b.jar\n-jvm-target\n21");
char *answer = kotlin_answer(thread, session, "[\"check\", [[\"Main.kt\", \"val n: Int = missing\"]]]");
kotlin_free(thread, answer);
kotlin_close(thread, session);
```

- `kotlin_open` takes a line for each argument: `-jdk <directory> -classpath <jars and directories>`, then any of `kotlinc`'s
  arguments, for a JVM's code; or the paths of klibs, for a web page's. It gives 0 where no session can be made of them.
- The JDK's classes are read from its directory. An isolate reads one JDK: a session for another needs an isolate of its own.
- One thread at a time asks a session. Another thread first attaches to the isolate (`graal_attach_thread`).
- Compiler plugins, such as Compose's or serialization's, and Java sources are not read.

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
the klibs of Kotlin/Wasm's libraries for JavaScript (`org.jetbrains.kotlin:kotlin-stdlib-wasm-js`), and
`KotlinSession(Target.Jvm(jdk, classpath, arguments))` for a JVM's code.

## Speed

In headless Chromium, on a Linux machine with 4 cores:

| | |
|---|---|
| Start and first answer | 1.9 s |
| An edit of two small files | 10 to 30 ms |
| 872 lines, first check | 1.6 s |
| 1,339 lines, an edit | 1.3 to 1.7 s |
| A completion in those | 0.15 s |

The native library and the engine on a JVM, on the same machine, given the modules of a program as they are:

| | Native library | JVM |
|---|---|---|
| 8 files, 2,000 lines: first check of all | 0.8 s | 9.2 s |
| An edit there | 0.05 to 0.1 s | 0.2 to 1 s |
| 45 files, 11,900 lines: first check of all | 4.0 s | 20 s |
| An edit there | 0.1 to 1 s | 0.2 to 2.1 s |
| 297 files, 68,000 lines: first check of one | 4.6 s | 21 s |
| An edit there | 0.5 to 2.4 s | 0.7 to 6 s |

On the largest of them the library used 1 GB of memory.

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

The native library is made on its own system, with that system's C compiler and 8 GB of free memory, in some 5 minutes:

```sh
./gradlew :engine:image && ./gradlew --stop
python3 native/image.py profile   # optional, some 7 minutes: a library made with it is a fifth faster
python3 native/image.py
python3 native/test.py            # its answers against the engine's on a JVM
```

[`native/image`](native/image) holds its C functions, the reflection an agent saw, and `Reflection.java`, which reads the rest from
the compiler's own code.

CI ([`ci.yml`](.github/workflows/ci.yml)) tests the engine on Windows, Linux and macOS and the page in Chrome, Edge, Firefox and
WebKit, then publishes: a push to `main` the snapshot of `gradle.properties`' version, a tag `release-<version>` that version.

## Licences

This repository's code is under the [AGPL 3.0](LICENSE). Kotlin's compiler is under the Apache License 2.0. The page's files
and the libraries also hold parts of GraalVM, whose terms let what it makes be given away free of charge. The texts are in the package's `licences` directory.
