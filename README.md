# kotlin-compiler-multiplatform

JetBrains' Kotlin compiler, as it is, in programs for Java, native and the web. A program is written on the compiler's own
classes (`org.jetbrains.kotlin:kotlin-compiler-embeddable`, 2.5.0), as for a JVM; GraalVM compiles the two together, ahead of
time. Nothing of the compiler is changed, and there is no API in between: modules, `internal`, `expect` and `actual`, Java
sources and `kotlinc`'s arguments are the compiler's own.

## Use

One line in a Gradle build with the `java`, `application` or Kotlin's `jvm` plugin:

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
    application
    id("com.isycat.kotlin-compiler-multiplatform") version "0.2.0"
}

dependencies { implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0") }

application { mainClass = "example.MainKt" }
```

| Task | Makes |
|---|---|
| `nativeImage` | An executable for the system it runs on (Windows x64, Linux x64, macOS Arm64), in `build/nativeImage`. With `tasks.nativeImage { sharedLibrary = true }` a library of the program's `@CEntryPoint` functions |
| `webImage` | WebAssembly and its script, in `build/webImage`. A page or its worker starts the program by `GraalVM.run([arguments], new GraalVM.Config())` |

Without that line the build is an ordinary one for a JVM. The plugin is on `https://repo.isycat.com` (releases, and `-SNAPSHOT`
versions from every push to `main`), which `pluginManagement` and `dependencyResolutionManagement` in `settings.gradle.kts` name.

Both tasks download GraalVM once, into Gradle's home. `nativeImage` needs the system's C compiler and 8 GB of free memory,
`webImage` 11 GB; each takes some 5 minutes. `arguments` adds to `native-image`'s own, `mainClass` starts an image elsewhere
than the application does, and `profile` takes a recording made with `--pgo-instrument`.

A build that runs GraalVM's own Gradle plugin or `native-image` for a native program takes
`com.isycat:kotlin-compiler-multiplatform:0.2.0` in place of JetBrains' dependency: it brings the compiler, and tells GraalVM
what it needs to compile it. That is what the compiler reflects on, read from its own jar and its plugins' as the image is built
([`CompilerFeature.java`](compiler/src/main/java/com/isycat/kotlin/compiler/CompilerFeature.java)), and the few methods of the
class library that GraalVM has to be given another way, each in a file of its own beside it.

## Compiler plugins

They work as they are, with `kotlinc`'s own arguments: `-Xplugin=<its jar>` and `-P plugin:<id>:<key>=<value>`, as a build gives
them. The plugin's jar is an ordinary dependency of the program too, at the compiler's version:

```kotlin
dependencies { implementation("org.jetbrains.kotlin:kotlin-compose-compiler-plugin-embeddable:2.5.0") }
```

The compiler reads in the jar that `-Xplugin` names which classes to make, and finds them in the image. Compose's,
serialization's, SAM-with-receiver's, assignment's and scripting's are tried; Gradle names scripting's
(`kotlin-scripting-compiler-embeddable`) in every compilation.

With `tasks.nativeImage { loadsPlugins = true }` the program also takes the jar of a plugin that it wasn't built with: GraalVM
(25i6, for such an image) loads its classes as the program runs, and compiles what they run most to machine code. The image is
some three times larger and half as slow again, with plugins or without, and building it takes 14 GB of free memory. It keeps what a plugin may call of the compiler, of Kotlin's
library and of Java's
([`PluginsFeature.java`](compiler/src/main/java/com/isycat/kotlin/compiler/PluginsFeature.java)); a plugin that calls something
else of them ends the program.

## What an image can't do

- Load a jar's classes while it runs, unless it is native and built with `loadsPlugins`: a compiler plugin, an annotation
  processor or a script's definition has to be on the program's class path as it is built.
- In a page there is no JDK and no disk. The program puts the libraries it compiles against, the JDK's classes too, into the
  image's own files, as [`examples/modules`](examples/modules) does.
- A browser's stack is smaller than a JVM's: code nested some 80 lambdas deep fails there, in Safari from some 26, and from fewer in its first seconds.
- A page needs garbage collected WebAssembly: Chrome and Edge from 119, Firefox from 120, Safari from 18.2.

## Examples

Each is a Gradle project of its own.

- [`modules`](examples/modules) compiles a project of three modules with `K2JVMCompiler` and `KotlinWasmCompiler`: `expect` and
  `actual`, `internal`, Kotlin and Java files that use each other, and Compose's and serialization's plugins. It says and makes the same on a JVM, native and in a page.
- [`kotlinc`](examples/kotlinc) is `kotlinc` itself, native, for any compiler plugin. Its test compiles files with five that it
  isn't built with, two of them not JetBrains': it says and makes the same as on a JVM.
- [`answers`](examples/answers) keeps the compiler running for an editor: a page's worker, or a native library, is asked for a
  file's problems, completions and descriptions as it is typed. Its page is published as
  `kotlin-compiler-multiplatform-browser`; its [README](examples/answers/README.md) has the requests.

## Building

`./gradlew publishAllPublicationsToStageRepository` puts the packages into `build/stage`, and
`./gradlew -p examples/modules nativeImage -Prepository=$PWD/build/stage` takes them from there.
`python scripts/one-line.py build/stage 0.2.0-SNAPSHOT` checks that the example is the same program with JetBrains' compiler alone.

CI ([`ci.yml`](.github/workflows/ci.yml)) builds both examples for every target, on Windows, Linux and macOS and in Chrome, Edge,
Firefox and WebKit, then publishes: a push to `main` the snapshot of `gradle.properties`' version, a tag `release-<version>`
that version.
Work is pushed to `dev`, which is tested the same and publishes nothing.

## Licences

This repository's code is under the [AGPL 3.0](LICENSE). Kotlin's compiler is under the Apache License 2.0. An image also holds
parts of GraalVM, whose terms let what it makes be given away free of charge: each task puts them beside what it made. One for a
page also holds jzlib, under a BSD licence.
