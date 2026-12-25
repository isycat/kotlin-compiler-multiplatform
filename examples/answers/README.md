# answers

Kotlin's compiler kept running where an editor needs it: it checks code as it is typed, completes names and says what they stand
for. The program is the same on a JVM (`KotlinSession`), in a page's worker and as a native library.

## In a page

`./gradlew -p examples/answers page` makes the files, with an `index.html` that uses them, in `build/page`; the package
`com.isycat:kotlin-compiler-multiplatform-browser` is a zip of them. Serve `k2.wasm` as `application/wasm` and compressed: 61 MB, 23 MB with gzip.

`<script src="browser.js"></script>` then gives the page `dittoK2`. The first request loads the compiler:

```js
const problems = JSON.parse(await dittoK2(JSON.stringify(["check", [["Main.kt", "val n: Int = missing"]]])))
// [[0, "UNRESOLVED_REFERENCE", true, 13, 20, "Unresolved reference 'missing'."]]
```

- Its promise has a `cancel()`, which drops a request not begun yet: an editor asks again with every edit.
- While the compiler loads, the window gets `dittok2` events, their `detail` `{loaded, size}` in bytes, then `{ready: true}`
  or `{failed: why}`.
- Without garbage collected WebAssembly `dittoK2` is not there. Chrome and Edge have it from 119, Firefox from 120, Safari from 18.2.
- A browser's stack is smaller than a JVM's: code nested some 80 lambdas, or 300 calls, deep is answered with a failure, in Safari from some 26 lambdas, and from fewer in its first seconds. The
  next request works.


## In a native program

`./gradlew -p examples/answers nativeImage` makes the library and its headers in `build/nativeImage`.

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
- The JDK's classes are read from its directory.
- One thread at a time asks a session. Another thread first attaches to the isolate (`graal_attach_thread`).

## Requests

A request is a line of JSON, `[what, sources, ...]`, a source `[path, text]`. The sources are one module. Offsets are in
UTF-16 units.

| Request | Answer |
|---|---|
| `["check", sources]` | Every source's problems, each `[source, kind, is an error, start, end, message]` |
| `["check", sources, source]` | Those of the one with that index |
| `["complete", sources, source, start, end]` | The offers for the word typed from `start` to `end`, each `[name, kind, detail, what is put in, where the caret goes in that]` |
| `["describe", sources, source, offset]` | `[what the name there stands for]`, or `[null]` |

A failure is answered with a string, its name. 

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

## Tests

`./gradlew -p examples/answers test` on a JVM; `node page-test.cjs chrome` in a browser, with playwright-core; and
`python native-test.py`, which compares the native library's answers with a JVM's, after `installDist nativeImage`.
