"""Compiles the engine to a native library with C functions, for the system this runs on, into native/build/library.
Windows x64, Linux x64 or macOS Arm64, 8 GB of free memory, some 5 minutes, and that system's C compiler.

    ./gradlew :engine:image && ./gradlew --stop && python native/image.py [profile]

With `profile`, records what the compiler does most into native/build/profile instead, which the library is then built
with where it is there, on any system: a fifth faster. GraalVM is downloaded into build/tools.
"""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys

here = Path(__file__).resolve().parent
sys.path.append(str(here.parent / "scripts"))
from graalvm import graalvm
import cases

engine, image = here.parent / "engine/build/image", here / "image"
out, work = here / "build/library", here / "build/image"
NAME = "kotlin-compiler"
profiles = here / "build/profile"

if not (engine / "stdlib.klib").is_file():
    raise SystemExit(f"{engine} has no stdlib.klib: run ./gradlew :engine:image first")
graal = graalvm()
windows = platform.system() == "Windows"
environment = {**os.environ, "JAVA_HOME": str(graal)}


def run(program, *arguments, **options):
    program = graal / "bin" / (program + (".cmd" if program == "native-image" else ".exe") if windows else program)
    subprocess.run(list(map(str, (program, *arguments))), check=True, env=environment, **options)


shutil.rmtree(work, ignore_errors=True)
for directory in ("classes", "read"):
    (work / directory).mkdir(parents=True)
jars = sorted(engine.glob("*.jar"))
classpath = os.pathsep.join(map(str, (work / "classes", *jars)))
run("javac", "-proc:none", "-d", work / "classes", "--add-modules", "org.graalvm.nativeimage", "-cp", classpath, *sorted((image / "com").rglob("*.java")))
run("java", image / "Reflection.java", work / "read/reachability-metadata.json", next(jar for jar in jars if jar.name.startswith("kotlin-compiler-embeddable-")),
    *(jar for jar in jars if not jar.name.startswith("kotlin-compiler-embeddable-")))
# The reflection an agent saw, over a web page's code and over a JVM's, and what is read from the compiler's own code.
metadata = ",".join(map(str, (here.parent / "browser/image", image, work / "read")))
options = ["-march=compatibility", "-cp", classpath, "-H:+UnlockExperimentalVMOptions", "-H:+AllowJRTFileSystem", f"-H:ConfigurationFileDirectories={metadata}"]

if sys.argv[1:] == ["profile"]:
    run("native-image", "--pgo-instrument", *options, "com.isycat.kotlin.compiler.KotlinSession", "-o", "train", cwd=work)
    profiles.mkdir(exist_ok=True)
    subprocess.run([work / "train", f"-Djava.home={graal}", f"-XX:ProfilesDumpFile={profiles / 'jvm.iprof'}", *cases.jvm(engine, graal)],
                   input="\n".join(cases.requests()).encode(), stdout=subprocess.DEVNULL, check=True)
    shutil.rmtree(work)
    raise SystemExit

# The compiler makes much and drops it soon: with room for it, the memory is cleaned up a third as often.
memory = ["-R:MinHeapSize=1g", "-R:MaxNewSize=256m"]
run("native-image", "--shared", "-O2", *([f"--pgo={profiles / 'jvm.iprof'}"] if profiles.exists() else []), *options, *memory, "-o", NAME, cwd=work)

shutil.rmtree(out, ignore_errors=True)
shutil.copytree(here.parent / "browser/licences", out / "licences")
(out / "licences/graalvm").mkdir()
for name in ("LICENSE.txt", "license-information-user-manual.zip"):
    shutil.copyfile(graal / name, out / "licences/graalvm" / name)
shutil.copyfile(here.parent / "LICENSE", out / "licences/LICENSE")
for name in (NAME + {"Windows": ".dll", "Darwin": ".dylib"}.get(platform.system(), ".so"), NAME + ".lib", NAME + ".h", "graal_isolate.h"):
    if (work / name).exists():
        shutil.copyfile(work / name, out / name)
shutil.rmtree(work)
print(out)
